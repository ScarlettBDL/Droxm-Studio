package com.droxm.studio

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private fun Kind.color() = when (this) {
    Kind.TEXT -> Color(0xFFF59E0B)
    Kind.IMAGE -> Color(0xFF10B981)
    Kind.AUDIO -> Color(0xFF3B82F6)
    Kind.SUBS -> Color(0xFF8B5CF6)
    Kind.GROUP -> Color(0xFF14B8A6)
    Kind.FX -> Color(0xFF6A4BD8)
    else -> Color(0xFFEC4899)
}

private fun Layer.label() = when (kind) {
    Kind.TEXT -> text
    Kind.IMAGE -> "Imagen"
    Kind.RECT -> "Cuadrado"
    Kind.CIRCLE -> "Círculo"
    Kind.TRIANGLE -> "Triángulo"
    Kind.STAR -> "Estrella"
    Kind.HEART -> "Corazón"
    Kind.ARROW -> "Flecha"
    Kind.AUDIO -> "Audio"
    Kind.PATH -> "Dibujo"
    Kind.GROUP -> "Grupo (${children.size})"
    Kind.FX -> "Efecto: ${videoFx.label}"
    Kind.SUBS -> "Subtítulos: " + words.take(6).joinToString(" ") { it.text }
}

/** Cursor fijo al centro; se arrastra para moverse y se pellizca para hacer zoom. */
@Composable
fun Timeline(vm: EditorViewModel, modifier: Modifier) {
    var dpPerSec by remember { mutableFloatStateOf(48f) }
    val density = LocalDensity.current.density
    val scroll = rememberScrollState()

    // Arrastrar mueve el tiempo, también en vertical entre capas; pellizcar hace zoom.
    var carry by remember { mutableFloatStateOf(0f) }
    BoxWithConstraints(
        modifier.testTag("timeline").clipToBounds().pointerInput(Unit) {
            detectTransformGestures { _, pan, zoom, _ ->
                dpPerSec = (dpPerSec * zoom).coerceIn(8f, 240f)
                carry -= pan.x / density / dpPerSec * 1000
                val ms = carry.toLong()
                carry -= ms
                if (ms != 0L || zoom != 1f) vm.seek(vm.playhead + ms)
                scroll.dispatchRawDelta(-pan.y)
            }
        }.pointerInput(Unit) {
            detectTapGestures { at ->
                // Tocar un hueco saca la selección y lleva el cursor a ese punto.
                vm.select(null)
                vm.seek(vm.playhead + ((at.x - size.width / 2f) / density / dpPerSec * 1000).toLong())
            }
        }
    ) {
        val screen = maxWidth
        val center = screen / 2
        // Las posiciones no dependen del cursor: todo se desplaza de una vez al dibujar,
        // así que mover el tiempo no vuelve a componer los bloques.
        fun x(ms: Long) = center + (ms / 1000f * dpPerSec).dp
        // Compose no admite medidas enormes: se acota el ancho máximo de un bloque.
        val maxBlock = (200_000f / density).dp
        fun w(ms: Long) = (ms / 1000f * dpPerSec).dp.coerceAtMost(maxBlock)
        // El contenedor abarca todo el proyecto: si no, lo que queda fuera de sus bordes no recibe toques.
        val total = (center + w(vm.project.durationMs) + screen).coerceAtMost(maxBlock)
        val shift = Modifier.wrapContentWidth(Alignment.Start, unbounded = true).width(total).fillMaxHeight().offset { IntOffset((-vm.playhead / 1000f * dpPerSec * density).toInt(), 0) }

        // La capa elegida siempre queda a la vista.
        val viewport = maxHeight
        LaunchedEffect(vm.selected, viewport, scroll.maxValue) {
            val i = vm.project.layers.indexOfFirst { it.id == vm.selected }
            if (i >= 0) scroll.animateScrollTo(((18 + 56 + 36 * (i + 1) - viewport.value) * density).toInt().coerceAtLeast(0))
        }

        Column(shift.padding(top = 18.dp).verticalScroll(scroll, enabled = false).padding(bottom = 8.dp)) {
            Box(Modifier.fillMaxWidth().height(56.dp)) {
                var start = 0L
                vm.project.clips.forEach { c ->
                    val left = x(start)
                    val width = w(c.durMs)
                    start += c.durMs
                    run {
                        Block(left, width, 56, Surface2, c.id == vm.selected, { vm.select(c.id) },
                            handles = Handles(vm, dpPerSec, density)) {
                            vm.thumbs[c.uri]?.let { Filmstrip(it) }
                            Text("%.1fs".format(c.durMs / 1000f), color = Color.White, fontSize = 10.sp,
                                modifier = Modifier.padding(4.dp).background(Color(0x99000000)).padding(horizontal = 3.dp))
                        }
                    }
                }
            }
            vm.project.layers.forEach { l ->
                key(l.id) {
                    Box(Modifier.fillMaxWidth().padding(top = 6.dp).height(30.dp)) {
                        // Mantener apretado y arrastrar mueve la capa en el tiempo.
                        val drag = Modifier.pointerInput(l.id) {
                            var start = 0L
                            var moved = 0f
                            detectDragGesturesAfterLongPress(
                                onDragStart = {
                                    vm.playing = false
                                    vm.select(l.id)
                                    vm.snapshot()
                                    start = vm.selectedLayer?.startMs ?: 0
                                    moved = 0f
                                },
                                onDrag = { change, amount ->
                                    change.consume()
                                    moved += amount.x
                                    val ms = (moved / density / dpPerSec * 1000).toLong()
                                    val reach = (10 / dpPerSec * 1000).toLong()
                                    vm.editLayer { it.copy(startMs = vm.snap((start + ms).coerceAtLeast(0), it, reach)) }
                                },
                            )
                        }
                        Block(x(l.startMs), w(l.durMs), 30, if (l.hidden) l.kind.color().copy(alpha = 0.35f) else l.kind.color(), l.id == vm.selected || vm.multi?.contains(l.id) == true,
                            { vm.select(l.id) }, drag,
                            handles = Handles(vm, dpPerSec, density)) {
                            Text(l.label(), color = Color.White, fontSize = 11.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.align(Alignment.CenterStart)
                                    // Se corre para que el borde para recortar no tape el nombre.
                                    .padding(horizontal = if (l.id == vm.selected) 18.dp else 8.dp))
                            l.keyTimes.filter { it in 0..l.durMs }.forEach { k ->
                                Box(Modifier.align(Alignment.BottomStart)
                                    .offset(x = (w(k) - 4.dp).coerceAtLeast(0.dp), y = (-2).dp)
                                    .size(7.dp).rotate(45f).background(Color.White))
                            }
                        }
                    }
                }
            }
        }
        // Iconos de cada pista, fijos a la izquierda.
        Box(Modifier.padding(top = 18.dp).width(28.dp).fillMaxHeight().clipToBounds()) {
            Column(Modifier.wrapContentHeight(Alignment.Top, unbounded = true).offset { IntOffset(0, -scroll.value) }) {
                TrackHead(Icons.Rounded.Movie, 56)
                vm.project.layers.forEach { l ->
                    Spacer(Modifier.height(6.dp))
                    TrackHead(if (l.locked) Icons.Rounded.Lock else l.kind.icon(), 30)
                }
            }
        }
        // Botones de transición en cada corte.
        if (vm.selectedClip == null && vm.multi == null) Box(shift.padding(top = 36.dp)) {
            var cut = 0L
            vm.project.clips.forEachIndexed { i, c ->
                if (i > 0) Box(
                    Modifier.offset(x = x(cut) - 10.dp, y = (-scroll.value / density).dp).size(20.dp)
                        .clip(RoundedCornerShape(5.dp)).background(Color.White)
                        .clickable { vm.select(c.id); vm.panel = "Transición" },
                    Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Compare, "Transición", Modifier.size(14.dp),
                        tint = if (c.transition == Transition.NONE) Color.Black else Accent)
                }
                cut += c.durMs
            }
        }
        // Regla de tiempo: marcas cada tantos segundos según el zoom.
        val step = when { dpPerSec >= 120 -> 1; dpPerSec >= 40 -> 2; dpPerSec >= 16 -> 5; else -> 15 }
        val half = (screen.value / 2 / dpPerSec).toInt() + step
        // Solo cambia al pasar de una marca a otra.
        val now by remember(step) { derivedStateOf { (vm.playhead / 1000).toInt() / step * step } }
        Box(shift) {
            for (sec in (now - half).coerceAtLeast(0)..(now + half)) {
                if (sec % step == 0 && sec * 1000L <= vm.project.durationMs) {
                    Text("%d:%02d".format(sec / 60, sec % 60), color = Muted, fontSize = 9.sp,
                        modifier = Modifier.offset(x = x(sec * 1000L) - 8.dp))
                }
            }
        }
        Box(Modifier.align(Alignment.Center).width(2.dp).fillMaxHeight().background(Color.White))
    }
}

private fun Kind.icon() = when (this) {
    Kind.TEXT -> Icons.Rounded.TextFields
    Kind.IMAGE -> Icons.Rounded.Image
    Kind.AUDIO -> Icons.Rounded.MusicNote
    Kind.SUBS -> Icons.Rounded.Subtitles
    Kind.FX -> Icons.Rounded.AutoFixHigh
    Kind.PATH -> Icons.Rounded.Draw
    Kind.GROUP -> Icons.Rounded.Layers
    else -> Icons.Rounded.Category
}

@Composable
private fun TrackHead(icon: ImageVector, height: Int) {
    Box(Modifier.width(28.dp).height(height.dp).background(Surface1), Alignment.Center) {
        Icon(icon, null, Modifier.size(15.dp), tint = Muted)
    }
}

/** La miniatura repetida a lo largo del clip. */
@Composable
private fun Filmstrip(image: ImageBitmap) {
    Canvas(Modifier.fillMaxSize()) {
        val side = size.height.toInt().coerceAtLeast(1)
        val crop = minOf(image.width, image.height)
        val from = IntOffset((image.width - crop) / 2, (image.height - crop) / 2)
        var x = 0
        while (x < size.width) {
            drawImage(image, from, IntSize(crop, crop), IntOffset(x, 0), IntSize(side, side))
            x += side + 1
        }
    }
}

private class Handles(val vm: EditorViewModel, val dpPerSec: Float, val density: Float)

@Composable
private fun Block(
    left: Dp, width: Dp, height: Int, color: Color, selected: Boolean, onClick: () -> Unit,
    extra: Modifier = Modifier, handles: Handles, content: @Composable BoxScope.() -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        Modifier.offset(x = left)
            .wrapContentWidth(Alignment.Start, unbounded = true)
            .width(width).height(height.dp).padding(horizontal = 1.dp)
            .clip(shape).background(color)
            .then(if (selected) Modifier.border(2.dp, Color.White, shape) else Modifier)
            .clickable(onClick = onClick)
            .then(extra),
    ) {
        content()
        // Bordes para acortar o alargar.
        if (selected && handles.vm.multi == null) {
            Handle(handles, true, Modifier.align(Alignment.CenterStart))
            Handle(handles, false, Modifier.align(Alignment.CenterEnd))
        }
    }
}

@Composable
private fun Handle(h: Handles, left: Boolean, modifier: Modifier) {
    Box(
        modifier.width(14.dp).fillMaxHeight().background(Color.White).testTag(if (left) "inicio" else "fin")
            .pointerInput(h.dpPerSec) {
                var carry = 0f
                detectHorizontalDragGestures(onDragStart = { h.vm.playing = false; h.vm.snapshot(); carry = 0f }) { change, amount ->
                    change.consume()
                    carry += amount / h.density / h.dpPerSec * 1000
                    val ms = carry.toLong()
                    carry -= ms
                    h.vm.resize(left, ms)
                }
            },
        Alignment.Center,
    ) { Box(Modifier.width(2.dp).height(12.dp).background(Color.Black)) }
}

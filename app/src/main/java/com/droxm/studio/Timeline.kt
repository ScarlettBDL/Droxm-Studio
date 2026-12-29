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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.font.FontWeight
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
    Kind.TEXT -> Color(0xFFB4477F)
    Kind.IMAGE -> Color(0xFF27606B)
    Kind.AUDIO -> Color(0xFF1F7A55)
    Kind.SUBS -> Color(0xFF7C5CFF)
    Kind.GROUP -> Color(0xFF3B4F7D)
    Kind.FX -> Color(0xFF6A4BD8)
    Kind.CAMERA -> Color(0xFF0E8A6A)
    Kind.BACKDROP -> Color(0xFF8A3D6E)
    Kind.VIDEO -> Color(0xFF2B5C9E)
    else -> Color(0xFF7A5738)
}

private val CLIP_COLORS = listOf(Color(0xFF27606B), Color(0xFF3B4F7D), Color(0xFF7A5738))

private fun Layer.label() = when (kind) {
    Kind.TEXT -> text
    Kind.IMAGE -> "Imagen"
    Kind.VIDEO -> "Video"
    Kind.PHONE -> "Celular"
    Kind.CAMERA -> "Cámara"
    Kind.BACKDROP -> "Fondo"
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

private const val RULER = 20
private const val MAIN = 52
private const val ROW = 34
private const val GAP = 4

/** Las capas visibles van arriba del video y el audio abajo, como se apilan. */
private fun Project.rows() = layers.filter { it.kind != Kind.AUDIO }.asReversed() to layers.filter { it.kind == Kind.AUDIO }

/** Iconos de pista a la izquierda y, al lado, la línea de tiempo con el cursor al centro. */
@Composable
fun Timeline(vm: EditorViewModel, modifier: Modifier) {
    val scroll = rememberScrollState()
    val (above, below) = vm.project.rows()
    Row(modifier.background(Surface1)) {
        Box(Modifier.width(44.dp).fillMaxHeight().padding(top = RULER.dp).clipToBounds()) {
            Column(Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true)
                .offset { IntOffset(0, -scroll.value) }) {
                above.forEach { TrackHead(if (it.locked) Icons.Rounded.Lock else it.kind.icon(), ROW) }
                TrackHead(Icons.Rounded.Image, MAIN)
                below.forEach { TrackHead(if (it.locked) Icons.Rounded.Lock else it.kind.icon(), ROW) }
            }
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(Surface3))
        Tracks(vm, Modifier.weight(1f).fillMaxHeight(), scroll)
    }
}

/** Se arrastra para moverse y se pellizca para hacer zoom. */
@Composable
private fun Tracks(vm: EditorViewModel, modifier: Modifier, scroll: ScrollState) {
    var dpPerSec by remember { mutableFloatStateOf(64f) }
    val density = LocalDensity.current.density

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

        val (above, below) = vm.project.rows()
        // La capa elegida siempre queda a la vista.
        val viewport = maxHeight
        LaunchedEffect(vm.selected, viewport, scroll.maxValue) {
            val up = above.indexOfFirst { it.id == vm.selected }
            val down = below.indexOfFirst { it.id == vm.selected }
            val bottom = when {
                up >= 0 -> (ROW + GAP) * (up + 1)
                down >= 0 -> (ROW + GAP) * (above.size + down + 1) + MAIN + GAP
                else -> return@LaunchedEffect
            }
            scroll.animateScrollTo(((RULER + bottom - viewport.value) * density).toInt().coerceAtLeast(0))
        }

        Column(shift.padding(top = RULER.dp).verticalScroll(scroll, enabled = false).padding(bottom = 30.dp)) {
            above.forEach { l -> key(l.id) { LayerRow(vm, l, dpPerSec, density, x(l.startMs), w(l.durMs)) } }
            Box(Modifier.fillMaxWidth().padding(bottom = GAP.dp).height(MAIN.dp)) {
                var start = 0L
                vm.project.clips.forEachIndexed { i, c ->
                    val left = x(start)
                    val width = w(c.durMs)
                    start += c.durMs
                    Block(left, width, MAIN, CLIP_COLORS[i % CLIP_COLORS.size], c.id == vm.selected, { vm.select(c.id) },
                        handles = Handles(vm, dpPerSec, density)) {
                        vm.thumbs[c.uri]?.let { Box(Modifier.fillMaxSize().alpha(0.35f)) { Filmstrip(it) } }
                        ClipName(if (c.isImage) Icons.Rounded.Image else Icons.Rounded.Movie,
                            "${if (c.isImage) "Foto" else "Video"} ${i + 1} · %.1fs".format(c.durMs / 1000f), c.id == vm.selected)
                    }
                }
                // Botón para sumar más al final de la pista principal.
                Box(Modifier.offset(x = x(vm.project.durationMs) + 4.dp).size(MAIN.dp).clip(RoundedCornerShape(7.dp))
                    .background(Color.White).clickable { vm.panel = "Medios" }, Alignment.Center) {
                    Icon(Icons.Rounded.Add, "Agregar clip", tint = Color.Black)
                }
                // Botones de transición en cada corte.
                if (vm.selectedClip == null && vm.multi == null) {
                    var cut = 0L
                    vm.project.clips.forEachIndexed { i, c ->
                        if (i > 0) Box(
                            Modifier.offset(x = x(cut) - 10.dp, y = 16.dp).size(20.dp)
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
            }
            below.forEach { l -> key(l.id) { LayerRow(vm, l, dpPerSec, density, x(l.startMs), w(l.durMs)) } }
        }
        // Regla de tiempo: marcas cada tantos segundos según el zoom.
        val step = when { dpPerSec >= 56 -> 1; dpPerSec >= 40 -> 2; dpPerSec >= 16 -> 5; else -> 15 }
        val half = (screen.value / 2 / dpPerSec).toInt() + step
        // Solo cambia al pasar de una marca a otra.
        val now by remember(step) { derivedStateOf { (vm.playhead / 1000).toInt() / step * step } }
        Box(shift) {
            for (sec in (now - half).coerceAtLeast(0)..(now + half)) {
                if (sec % step == 0 && sec * 1000L <= vm.project.durationMs) {
                    Text("%02d:%02d".format(sec / 60, sec % 60), color = Muted, fontSize = 10.sp,
                        modifier = Modifier.offset(x = x(sec * 1000L), y = 3.dp))
                }
            }
        }
        // Cursor con la punta arriba.
        Canvas(Modifier.align(Alignment.Center).width(12.dp).fillMaxHeight()) {
            val mid = size.width / 2
            drawRect(Color.White, Offset(mid - 1.dp.toPx(), 0f), Size(2.dp.toPx(), size.height))
            drawPath(Path().apply { moveTo(0f, 0f); lineTo(size.width, 0f); lineTo(mid, 7.dp.toPx()); close() }, Color.White)
        }
    }
}

@Composable
private fun LayerRow(vm: EditorViewModel, l: Layer, dpPerSec: Float, density: Float, left: Dp, width: Dp) {
    Box(Modifier.fillMaxWidth().padding(bottom = GAP.dp).height(ROW.dp)) {
        // Mantener apretado y arrastrar mueve la capa en el tiempo.
        val drag = Modifier.pointerInput(l.id, dpPerSec) {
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
        val on = l.id == vm.selected || vm.multi?.contains(l.id) == true
        Block(left, width, ROW, if (l.hidden) l.kind.color().copy(alpha = 0.35f) else l.kind.color(), on,
            { vm.select(l.id) }, drag, handles = Handles(vm, dpPerSec, density)) {
            // Las pistas de audio dibujan una onda abajo.
            if (l.kind == Kind.AUDIO) Canvas(Modifier.fillMaxSize()) {
                var px = 0f
                var i = 0
                while (px < size.width) {
                    val tall = size.height * (0.18f + 0.3f * ((i * 37 % 11) / 11f))
                    drawRect(Color(0x55FFFFFF), Offset(px, size.height - tall), Size(2.dp.toPx(), tall))
                    px += 5.dp.toPx()
                    i++
                }
            }
            // Marcas del ritmo detectado.
            if (l.beats.isNotEmpty()) Canvas(Modifier.fillMaxSize()) {
                l.beats.forEach { b ->
                    val at = (b - l.trimMs) / 1000f * dpPerSec * density
                    if (at >= 0 && at <= size.width) drawRect(Color(0xFFFFE066), Offset(at, 0f), Size(2.dp.toPx(), size.height * 0.45f))
                }
            }
            ClipName(l.kind.icon(), l.label(), l.id == vm.selected)
            l.keyTimes.filter { it in 0..l.durMs }.forEach { k ->
                Box(Modifier.align(Alignment.BottomStart)
                    .offset(x = ((k / 1000f * dpPerSec).dp - 4.dp).coerceAtLeast(0.dp), y = (-2).dp)
                    .size(7.dp).rotate(45f).background(Color(0xFFFFB84D)))
            }
        }
    }
}

/** Icono y nombre dentro de un bloque; si está elegido, deja lugar a los bordes para recortar. */
@Composable
private fun BoxScope.ClipName(icon: ImageVector, name: String, selected: Boolean) {
    Row(Modifier.align(Alignment.CenterStart).padding(horizontal = if (selected) 16.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(14.dp), tint = Color.White)
        Spacer(Modifier.width(5.dp))
        Text(name, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
    }
}

private fun Kind.icon() = when (this) {
    Kind.TEXT -> Icons.Rounded.TextFields
    Kind.IMAGE -> Icons.Rounded.Image
    Kind.VIDEO -> Icons.Rounded.Movie
    Kind.AUDIO -> Icons.Rounded.MusicNote
    Kind.SUBS -> Icons.Rounded.Subtitles
    Kind.FX -> Icons.Rounded.AutoFixHigh
    Kind.CAMERA -> Icons.Rounded.Videocam
    Kind.BACKDROP -> Icons.Rounded.Wallpaper
    Kind.PATH -> Icons.Rounded.Draw
    Kind.GROUP -> Icons.Rounded.Layers
    else -> Icons.Rounded.Category
}

@Composable
private fun TrackHead(icon: ImageVector, height: Int) {
    Box(Modifier.fillMaxWidth().padding(bottom = GAP.dp).height(height.dp), Alignment.Center) {
        Icon(icon, null, Modifier.size(16.dp), tint = Muted)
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
    val shape = RoundedCornerShape(7.dp)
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
        modifier.width(11.dp).fillMaxHeight().background(Color.White).testTag(if (left) "inicio" else "fin")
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

package com.droxm.studio

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private fun Kind.color() = when (this) {
    Kind.TEXT -> Color(0xFFF59E0B)
    Kind.IMAGE -> Color(0xFF10B981)
    Kind.AUDIO -> Color(0xFF3B82F6)
    else -> Color(0xFFEC4899)
}

private fun Layer.label() = when (kind) {
    Kind.TEXT -> text
    Kind.IMAGE -> "Imagen"
    Kind.RECT -> "Cuadrado"
    Kind.CIRCLE -> "Círculo"
    Kind.TRIANGLE -> "Triángulo"
    Kind.STAR -> "Estrella"
    Kind.AUDIO -> "Audio"
}

/** Cursor fijo al centro; se arrastra para moverse y se pellizca para hacer zoom. */
@Composable
fun Timeline(vm: EditorViewModel, modifier: Modifier) {
    var dpPerSec by remember { mutableFloatStateOf(48f) }
    val density = LocalDensity.current.density
    val scroll = rememberScrollState()

    BoxWithConstraints(
        modifier.clipToBounds().pointerInput(Unit) {
            detectTransformGestures { _, pan, zoom, _ ->
                dpPerSec = (dpPerSec * zoom).coerceIn(8f, 240f)
                vm.playing = false
                val ms = (pan.x / density / dpPerSec * 1000).toLong()
                vm.playhead = (vm.playhead - ms).coerceIn(0, vm.project.durationMs)
                scroll.dispatchRawDelta(-pan.y)
            }
        }.pointerInput(Unit) { detectTapGestures { vm.selected = null } }
    ) {
        val screen = maxWidth
        val center = screen / 2
        fun x(ms: Long) = center + ((ms - vm.playhead) / 1000f * dpPerSec).dp
        fun w(ms: Long) = (ms / 1000f * dpPerSec).dp

        Column(Modifier.fillMaxSize().verticalScroll(scroll, enabled = false).padding(vertical = 8.dp)) {
            Box(Modifier.fillMaxWidth().height(56.dp)) {
                var start = 0L
                vm.project.clips.forEach { c ->
                    val left = x(start)
                    val width = w(c.durMs)
                    start += c.durMs
                    if (left < screen && left + width > 0.dp) {
                        Block(left, width, 56, Surface2, c.id == vm.selected, { vm.selected = c.id }) {
                            vm.thumbs[c.uri]?.let {
                                Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = 0.85f)
                            }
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
                                    vm.selected = l.id
                                    vm.snapshot()
                                    start = vm.selectedLayer?.startMs ?: 0
                                    moved = 0f
                                },
                                onDrag = { change, amount ->
                                    change.consume()
                                    moved += amount.x
                                    val ms = (moved / density / dpPerSec * 1000).toLong()
                                    vm.editLayer { it.copy(startMs = (start + ms).coerceAtLeast(0)) }
                                },
                            )
                        }
                        Block(x(l.startMs), w(l.durMs), 30, l.kind.color(), l.id == vm.selected,
                            { vm.selected = l.id }, drag) {
                            Text(l.label(), color = Color.White, fontSize = 11.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = 8.dp))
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
        Box(Modifier.align(Alignment.Center).width(2.dp).fillMaxHeight().background(Color.White))
    }
}

@Composable
private fun Block(
    left: androidx.compose.ui.unit.Dp, width: androidx.compose.ui.unit.Dp, height: Int,
    color: Color, selected: Boolean, onClick: () -> Unit, extra: Modifier = Modifier, content: @Composable BoxScope.() -> Unit,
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
        content = content,
    )
}

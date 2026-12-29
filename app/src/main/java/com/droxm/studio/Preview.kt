package com.droxm.studio

import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.net.Uri
import android.view.TextureView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlin.math.abs
import kotlin.math.hypot

@Composable
fun Preview(vm: EditorViewModel, modifier: Modifier, onAdd: () -> Unit) {
    val context = LocalContext.current
    val player = remember { ExoPlayer.Builder(context).build() }
    val audio = remember { mutableMapOf<Long, ExoPlayer>() }
    DisposableEffect(Unit) {
        onDispose { player.release(); audio.values.forEach { it.release() }; audio.clear() }
    }

    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_PAUSE) { vm.playing = false; audio.values.forEach { it.pause() }; player.pause() }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    val p = vm.project
    val index = p.clipIndexAt(vm.playhead)
    val clip = p.clips.getOrNull(index)

    LaunchedEffect(clip?.uri) {
        if (clip != null && !clip.isImage) {
            player.setMediaItem(MediaItem.fromUri(Uri.parse(clip.uri)))
            player.prepare()
            player.seekTo(clip.sourceMs(vm.playhead - p.clipStart(index)))
        } else player.clearMediaItems()
    }
    // En pausa, el video sigue al cursor. Se espera cada cuadro antes de pedir el siguiente:
    // si no, al arrastrar rápido cada búsqueda cancela la anterior y la imagen queda congelada.
    LaunchedEffect(vm.playing) {
        if (vm.playing) return@LaunchedEffect
        player.pause()
        snapshotFlow {
            val proj = vm.project
            val i = proj.clipIndexAt(vm.playhead)
            proj.clips.getOrNull(i)?.takeIf { !it.isImage }?.let { it.uri to it.sourceMs(vm.playhead - proj.clipStart(i)) }
        }.conflate().collect { target ->
            val (uri, at) = target ?: return@collect
            var waited = 0
            while (waited < 600 && (player.currentMediaItem?.localConfiguration?.uri?.toString() != uri ||
                    player.playbackState != Player.STATE_READY)) {
                delay(15)
                waited += 15
            }
            player.seekTo(at)
        }
    }
    LaunchedEffect(clip?.speed, clip?.volume) {
        player.setPlaybackSpeed(clip?.speed ?: 1f)
        player.volume = clip?.volume ?: 1f
    }
    // Reloj maestro: el video manda cuando hay video; con fotos avanza solo.
    LaunchedEffect(vm.playing) {
        if (!vm.playing) { audio.values.forEach { it.pause() }; player.pause(); return@LaunchedEffect }
        if (vm.playhead >= vm.project.durationMs - 50) vm.playhead = 0
        var last = withFrameMillis { it }
        var current = -1
        while (vm.playing) {
            val now = withFrameMillis { it }
            val dt = now - last
            last = now
            val proj = vm.project
            val i = proj.clipIndexAt(vm.playhead)
            val c = proj.clips.getOrNull(i) ?: break
            val begin = proj.clipStart(i)
            var t = vm.playhead
            if (c.isImage) {
                current = i
                player.pause()
                t += dt
            } else {
                val item = player.currentMediaItem?.localConfiguration?.uri?.toString()
                if (item != c.uri) continue // todavía cargando
                if (current != i) {
                    current = i
                    player.setPlaybackSpeed(c.speed)
                    player.volume = c.volume
                    player.seekTo(c.sourceMs(t - begin))
                    player.play()
                }
                if (!player.playWhenReady) player.play()
                if (player.playbackState == Player.STATE_ENDED) t = begin + c.durMs
                else if (player.isPlaying) t = begin + ((player.currentPosition - c.trimMs) / c.speed).toLong().coerceAtLeast(0)
            }
            if (t >= begin + c.durMs) { t = begin + c.durMs; current = -1 }
            val stop = vm.stopAt
            if (stop != null && t >= stop) { t = stop; vm.stopAt = null; vm.playing = false }
            vm.playhead = t.coerceAtMost(proj.durationMs)
            if (t >= proj.durationMs) vm.playing = false

            val tracks = proj.layers.filter { it.kind == Kind.AUDIO && !it.hidden }
            audio.keys.filter { id -> tracks.none { it.id == id } }.forEach { audio.remove(it)?.release() }
            tracks.forEach { a ->
                val ap = audio.getOrPut(a.id) {
                    ExoPlayer.Builder(context).build().apply { setMediaItem(MediaItem.fromUri(Uri.parse(a.uri))); prepare() }
                }
                ap.volume = (a.volume * a.fadeGain(t - a.startMs) * a.gain.at(t - a.startMs)).coerceIn(0f, 1f)
                if (vm.playing && t >= a.startMs && t < a.endMs) {
                    val want = a.trimMs + t - a.startMs
                    if (!ap.playWhenReady || abs(ap.currentPosition - want) > 250) ap.seekTo(want)
                    ap.play()
                } else ap.pause()
            }
        }
    }

    var fresh by remember { mutableStateOf(false) }
    val matrix = clip?.let { p.colorAt(it, vm.playhead) }

    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val ratio = p.ratio.w.toFloat() / p.ratio.h
        val boxW = if (maxWidth / maxHeight > ratio) maxHeight * ratio else maxWidth
        val boxH = boxW / ratio
        Box(
            Modifier.size(boxW, boxH).background(Color.Black).clipToBounds().testTag("preview")
                .pointerInput(Unit) {
                    detectTapGestures { at ->
                        val hit = vm.renderer.hit(at.x, at.y, size.width.toFloat(), size.height.toFloat(),
                            vm.playhead, vm.project)
                        if (vm.draft == null) vm.select(hit?.id)
                    }
                }
                .pointerInput(Unit) {
                    // Cada gesto nuevo crea un solo punto de deshacer.
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        fresh = true
                    }
                }
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, turn ->
                        if (vm.draft != null || vm.targets.none { it.visibleAt(vm.playhead) && it.kind != Kind.FX && !it.locked }) return@detectTransformGestures
                        if (fresh) { vm.playing = false; vm.snapshot(); fresh = false }
                        vm.transform(pan.x / size.width, pan.y / size.height, zoom, turn)
                    }
                }
                .pointerInput(Unit) {
                    // Mientras se dibuja, los toques van al dibujo. Va último para recibir el dedo antes
                    // que el gesto de mover capas.
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        val d = vm.draft ?: return@awaitEachGesture
                        down.consume()
                        val w = size.width.toFloat()
                        fun point(p: Offset) = Pt(p.x / w, p.y / w)
                        if (d.pencil) {
                            var points = listOf(point(down.position))
                            vm.draft = d.copy(points = points)
                            drag(down.id) { change ->
                                val next = point(change.position)
                                val last = points.last()
                                if (hypot(next.x - last.x, next.y - last.y) > 0.015f) {
                                    points = points + next
                                    vm.draft = vm.draft?.copy(points = points)
                                }
                                change.consume()
                            }
                        } else {
                            // Tocar un punto lo agarra; tocar en otro lado crea uno nuevo.
                            val at = point(down.position)
                            var index = d.points.indexOfFirst { hypot(it.x - at.x, it.y - at.y) < 0.05f }
                            val isNew = index < 0
                            var points = if (isNew) d.points + at else d.points
                            if (isNew) index = points.lastIndex
                            vm.draft = d.copy(points = points)
                            var moved = false
                            drag(down.id) { change ->
                                val next = point(change.position)
                                if (moved || hypot(next.x - at.x, next.y - at.y) > 0.015f) {
                                    moved = true
                                    points = points.toMutableList().also { it[index] = next.copy(smooth = it[index].smooth) }
                                    vm.draft = vm.draft?.copy(points = points)
                                }
                                change.consume()
                            }
                            if (!isNew && !moved) {
                                points = points.toMutableList().also { it[index] = it[index].copy(smooth = !it[index].smooth) }
                                vm.draft = vm.draft?.copy(points = points)
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            if (clip == null) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Pill("+  Agregar video o foto", onClick = onAdd)
                    Text("para empezar", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                }
            } else {
                val cr = if (clip.width > 0 && clip.height > 0) clip.width.toFloat() / clip.height else ratio
                // Con un cuarto de vuelta el cuadro se acomoda con los lados cambiados.
                val odd = clip.turn % 2 == 1
                val (bw, bh) = if (odd) boxH to boxW else boxW to boxH
                val fitted = if (cr > bw / bh) Modifier.size(bw, bw / cr) else Modifier.size(bh * cr, bh)
                val begin = p.clipStart(index)
                // Se lee el tiempo al dibujar, sin volver a componer en cada cuadro.
                val fit = fitted.graphicsLayer {
                    val (s, tx) = clip.motion.at(((vm.playhead - begin) / clip.durMs.toFloat()).coerceIn(0f, 1f))
                    scaleX = s * if (clip.mirror) -1f else 1f
                    scaleY = s
                    rotationZ = clip.turn * 90f
                    translationX = tx * boxW.toPx() / 2
                }
                // La inclinación 3D va por fuera de todo lo del video, como al exportar.
                Box(Modifier.fillMaxSize().graphicsLayer {
                    val tilt = vm.project.tiltAt(clip, vm.playhead)
                    rotationX = tilt.x
                    rotationY = tilt.y
                    scaleX = tilt.scale
                    scaleY = tilt.scale
                    cameraDistance = FOCAL * size.width / 72f
                    this.clip = !tilt.flat
                }, contentAlignment = Alignment.Center) {
                // Los efectos de movimiento afectan al cuadro entero, igual que al exportar.
                Box(Modifier.fillMaxSize().graphicsLayer {
                    val g = vm.project.geomAt(vm.playhead)
                    scaleX = g.scale
                    scaleY = g.scale
                    rotationZ = g.turn
                    translationX = g.dx * size.width
                    translationY = g.dy * size.height
                }, contentAlignment = Alignment.Center) {
                // Encuadre del clip, entre el movimiento y los efectos (mismo orden que al exportar).
                Box(Modifier.fillMaxSize().graphicsLayer {
                    scaleX = clip.zoom
                    scaleY = clip.zoom
                    rotationZ = clip.angle
                    translationX = clip.panX * size.width
                    translationY = clip.panY * size.height
                }, contentAlignment = Alignment.Center) {
                if (clip.isImage) {
                    vm.renderer.bitmap(clip.uri)?.let {
                        Image(it.asImageBitmap(), null, fit, contentScale = ContentScale.Fit,
                            colorFilter = matrix?.let { m -> ColorFilter.colorMatrix(ColorMatrix(m)) })
                    }
                } else {
                    key(clip.uri) {
                        AndroidView(
                            factory = { TextureView(it).also(player::setVideoTextureView) },
                            modifier = fit,
                            update = { view ->
                                view.setLayerPaint(matrix?.let {
                                    Paint().apply { colorFilter = ColorMatrixColorFilter(it) }
                                })
                            },
                        )
                    }
                }
                }
                }
                }
            }
            Canvas(Modifier.fillMaxSize()) {
                if (vm.guides) {
                    // Tercios y margen seguro para textos.
                    val line = Color(0x66FFFFFF)
                    for (k in 1..2) {
                        drawLine(line, Offset(size.width * k / 3, 0f), Offset(size.width * k / 3, size.height), 1.dp.toPx())
                        drawLine(line, Offset(0f, size.height * k / 3), Offset(size.width, size.height * k / 3), 1.dp.toPx())
                    }
                    drawRect(Color(0x66FACC15), Offset(size.width * 0.06f, size.height * 0.06f),
                        androidx.compose.ui.geometry.Size(size.width * 0.88f, size.height * 0.88f), style = Stroke(1.dp.toPx()))
                    // En vertical, lo que TikTok y Reels no tapan con sus botones.
                    if (vm.project.ratio == Ratio.VERTICAL) drawRect(Color(0x662EE6C5),
                        Offset(size.width * SAFE_LEFT, size.height * SAFE_TOP),
                        androidx.compose.ui.geometry.Size(size.width * (1 - SAFE_LEFT - SAFE_RIGHT), size.height * (1 - SAFE_TOP - SAFE_BOTTOM)),
                        style = Stroke(1.dp.toPx()))
                }
                drawIntoCanvas {
                    vm.renderer.draw(it.nativeCanvas, size.width, size.height, vm.playhead, vm.project)
                }
                // El dibujo en curso, con sus puntos para agarrarlos.
                vm.draft?.let { d ->
                    val path = android.graphics.Path()
                    buildPath(path, d.points, d.closed, size.width)
                    val shape = path.asComposePath()
                    if (d.filled) drawPath(shape, Color(d.color))
                    drawPath(shape, Color(d.color), style = Stroke(d.stroke * size.width, cap = StrokeCap.Round))
                    if (!d.pencil) d.points.forEach { p ->
                        val center = Offset(p.x * size.width, p.y * size.width)
                        drawCircle(Color.White, 6.dp.toPx(), center)
                        drawCircle(Accent, 4.dp.toPx(), center)
                    }
                }
            }
        }
    }
}

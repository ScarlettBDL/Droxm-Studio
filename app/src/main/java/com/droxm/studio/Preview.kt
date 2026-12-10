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
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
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

@Composable
fun Preview(vm: EditorViewModel, modifier: Modifier) {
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

            val tracks = proj.layers.filter { it.kind == Kind.AUDIO }
            audio.keys.filter { id -> tracks.none { it.id == id } }.forEach { audio.remove(it)?.release() }
            tracks.forEach { a ->
                val ap = audio.getOrPut(a.id) {
                    ExoPlayer.Builder(context).build().apply { setMediaItem(MediaItem.fromUri(Uri.parse(a.uri))); prepare() }
                }
                ap.volume = a.volume
                if (vm.playing && t >= a.startMs && t < a.endMs) {
                    val want = a.trimMs + t - a.startMs
                    if (!ap.playWhenReady || abs(ap.currentPosition - want) > 250) ap.seekTo(want)
                    ap.play()
                } else ap.pause()
            }
        }
    }

    var fresh by remember { mutableStateOf(false) }
    val matrix = clip?.colorMatrix()

    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val ratio = p.ratio.w.toFloat() / p.ratio.h
        val boxW = if (maxWidth / maxHeight > ratio) maxHeight * ratio else maxWidth
        val boxH = boxW / ratio
        Box(
            Modifier.size(boxW, boxH).background(Color.Black).clipToBounds().testTag("preview")
                .pointerInput(Unit) {
                    detectTapGestures { at ->
                        val hit = vm.renderer.hit(at.x, at.y, size.width.toFloat(), size.height.toFloat(),
                            vm.playhead, vm.project.layers)
                        vm.select(hit?.id)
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
                        val l = vm.selectedLayer ?: return@detectTransformGestures
                        if (!l.visibleAt(vm.playhead)) return@detectTransformGestures
                        if (fresh) { vm.playing = false; vm.snapshot(); fresh = false }
                        vm.transform(pan.x / size.width, pan.y / size.height, zoom, turn)
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            if (clip == null) {
                Text("Agregá un video o una foto", color = Muted)
            } else {
                val cr = if (clip.width > 0 && clip.height > 0) clip.width.toFloat() / clip.height else ratio
                val fit = if (cr > ratio) Modifier.size(boxW, boxW / cr) else Modifier.size(boxH * cr, boxH)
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
            Canvas(Modifier.fillMaxSize()) {
                drawIntoCanvas {
                    vm.renderer.draw(it.nativeCanvas, size.width, size.height, vm.playhead, vm.project)
                }
            }
        }
    }
}

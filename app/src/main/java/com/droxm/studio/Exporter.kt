package com.droxm.studio

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.ScaleAndRotateTransformation
import java.nio.ByteBuffer
import java.nio.ByteOrder
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbMatrix
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.*
import java.io.File

/** Capas sobre un clip. El tiempo se mide desde el primer cuadro que recibe. */
private class LayersOverlay(
    private val renderer: Renderer, private val project: Project, private val clipStartMs: Long,
    private val width: Int, private val height: Int,
) : BitmapOverlay() {
    private var firstUs = Long.MIN_VALUE
    private var flip = 0
    // Se crean al pedir el primer cuadro: con muchos clips no se reservan todos de golpe.
    private val buffers by lazy {
        Array(2) { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) }
    }

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        if (firstUs == Long.MIN_VALUE) firstUs = presentationTimeUs
        val t = clipStartMs + (presentationTimeUs - firstUs) / 1000
        flip = 1 - flip
        val out = buffers[flip]
        out.eraseColor(Color.TRANSPARENT)
        renderer.draw(Canvas(out), out.width.toFloat(), out.height.toFloat(), t, project)
        return out
    }
}

/** Baja o sube el volumen en los extremos del audio (solo PCM de 16 bits). */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class FadeProcessor(val inMs: Long, val outMs: Long, val totalMs: Long, val gain: Prop) : BaseAudioProcessor() {
    private var frames = 0L

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val out = replaceOutputBuffer(inputBuffer.remaining()).order(ByteOrder.nativeOrder())
        val channels = inputAudioFormat.channelCount
        val rate = inputAudioFormat.sampleRate
        val src = inputBuffer.order(ByteOrder.nativeOrder())
        while (src.remaining() >= 2 * channels) {
            val ms = frames * 1000f / rate
            var g = gain.at(ms.toLong()).coerceIn(0f, 2f)
            if (inMs > 0 && ms < inMs) g = minOf(g, ms / inMs)
            if (outMs > 0 && totalMs - ms < outMs) g = minOf(g, ((totalMs - ms) / outMs).coerceAtLeast(0f))
            repeat(channels) { out.putShort((src.getShort() * g).toInt().coerceIn(-32768, 32767).toShort()) }
            frames++
        }
        out.flip()
    }
}

class Exporter(private val context: Context, private val renderer: Renderer) {
    private var transformer: Transformer? = null
    private val file = File(context.cacheDir, "export.mp4")

    @Volatile private var cancelled = false
    /** Ruta, dentro de la galería, del último archivo guardado. */
    var saved: String? = null
        private set

    /** [gif] exporta en chico y después lo convierte; [uhd] triplica la base de 720p. */
    fun start(project: Project, hd: Boolean, uhd: Boolean = false, gif: Boolean = false, fps: Int = 0, onDone: (String?) -> Unit) {
        cancelled = false
        saved = null
        val scale = when { gif -> 0.5f; uhd -> 3f; hd -> 1.5f; else -> 1f }
        runCatching {
            file.delete()
            val t = Transformer.Builder(context)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        if (!gif) {
                            onDone(runCatching { saveToGallery() }.exceptionOrNull()?.message)
                            return
                        }
                        // Convertir lleva un rato: fuera del hilo de la pantalla.
                        val main = android.os.Handler(android.os.Looper.getMainLooper())
                        Thread {
                            val error = runCatching { saveGif() }.exceptionOrNull()
                            file.delete()
                            if (!cancelled) main.post { onDone(error?.let { it.message ?: "No se pudo crear el GIF" }) }
                        }.start()
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        onDone("${exportException.errorCodeName}: ${exportException.cause?.message ?: exportException.message}")
                    }
                })
                .build()
            transformer = t
            t.start(composition(project, scale, fps), file.absolutePath)
        }.onFailure { onDone(it.message ?: "No se pudo exportar") }
    }

    fun progress(): Int {
        val holder = ProgressHolder()
        return if (transformer?.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) holder.progress else 0
    }

    fun cancel() {
        cancelled = true
        transformer?.cancel()
        transformer = null
    }

    private fun composition(p: Project, scale: Float, fps: Int): Composition {
        val width = (p.ratio.w * scale).toInt()
        val height = (p.ratio.h * scale).toInt()
        val video = p.clips.mapIndexed { i, c ->
            val item = MediaItem.Builder().setUri(Uri.parse(c.uri))
            if (c.isImage) {
                item.setImageDurationMs(c.durMs)
                item.setMimeType(context.contentResolver.getType(Uri.parse(c.uri)))
            } else {
                item.setClippingConfiguration(clipping(c.trimMs, (c.durMs * c.speed).toLong()))
            }
            val video = mutableListOf<Effect>()
            val audio = mutableListOf<AudioProcessor>()
            if (!c.isImage && c.speed != 1f) {
                video.add(SpeedChangeEffect(c.speed))
                audio.add(SonicAudioProcessor().apply { setSpeed(c.speed) })
            }
            if (!c.isImage && c.volume != 1f) audio.add(volume(c.volume))
            if (c.turn != 0 || c.mirror) video.add(ScaleAndRotateTransformation.Builder()
                .setScale(if (c.mirror) -1f else 1f, 1f)
                .setRotationDegrees(((4 - c.turn) % 4) * 90f).build())
            val begin = p.clipStart(i)
            val hasFx = p.layers.any { (it.kind == Kind.FX || it.kind == Kind.CAMERA) && !it.hidden && it.startMs < begin + c.durMs && it.endMs > begin } ||
                c.transition.moves || p.clips.getOrNull(i + 1)?.transition?.moves == true
            // El color va antes del encuadre para no teñir las bandas negras.
            if (hasFx) {
                var first = Long.MIN_VALUE
                video.add(RgbMatrix { us, _ ->
                    if (first == Long.MIN_VALUE) first = us
                    glMatrix(p.colorAt(c, begin + (us - first) / 1000) ?: android.graphics.ColorMatrix().array)
                })
            } else c.colorMatrix()?.let { m -> val gl = glMatrix(m); video.add(RgbMatrix { _, _ -> gl }) }
            video.add(Presentation.createForWidthAndHeight(width, height, Presentation.LAYOUT_SCALE_TO_FIT))
            if (c.motion != Motion.NONE) {
                var first = Long.MIN_VALUE
                video.add(MatrixTransformation { us ->
                    if (first == Long.MIN_VALUE) first = us
                    val (s, tx) = c.motion.at(((us - first) / 1000f / c.durMs).coerceIn(0f, 1f))
                    android.graphics.Matrix().apply { setScale(s, s); postTranslate(tx, 0f) }
                })
            }
            if (c.zoom != 1f || c.panX != 0f || c.panY != 0f || c.angle != 0f) {
                val aspect = width.toFloat() / height
                video.add(MatrixTransformation { _ ->
                    android.graphics.Matrix().apply {
                        setScale(aspect * c.zoom, c.zoom)
                        postRotate(-c.angle)
                        postScale(1 / aspect, 1f)
                        postTranslate(c.panX * 2, -c.panY * 2)
                    }
                })
            }
            if (hasFx) {
                var first = Long.MIN_VALUE
                video.add(MatrixTransformation { us ->
                    if (first == Long.MIN_VALUE) first = us
                    val g = p.geomAt(begin + (us - first) / 1000)
                    val aspect = width.toFloat() / height
                    android.graphics.Matrix().apply {
                        // En OpenGL el eje Y va hacia arriba y ambos ejes miden de -1 a 1.
                        setScale(aspect * g.scale, g.scale)
                        postRotate(-g.turn)
                        postScale(1 / aspect, 1f)
                        postTranslate(g.dx * 2, -g.dy * 2)
                    }
                })
            }
            if (p.uses3d(c, begin, begin + c.durMs)) {
                var first = Long.MIN_VALUE
                video.add(TiltEffect { us ->
                    if (first == Long.MIN_VALUE) first = us
                    p.tiltAt(c, begin + (us - first) / 1000)
                })
            }
            if (needsOverlay(p, i)) video.add(OverlayEffect(listOf<TextureOverlay>(
                LayersOverlay(renderer, p, p.clipStart(i), width, height))))
            // Solo puede bajar los cuadros por segundo de un video, no inventarlos.
            if (fps > 0 && !c.isImage) video.add(androidx.media3.effect.FrameDropEffect.createDefaultFrameDropEffect(fps.toFloat()))
            val edited = EditedMediaItem.Builder(item.build()).setEffects(Effects(audio, video))
            if (c.isImage) edited.setDurationUs(c.durMs * 1000).setFrameRate(if (fps > 0) fps else 30)
            edited.build()
        }
        val sequences = mutableListOf(EditedMediaItemSequence.Builder().addItems(video).build())
        // Cada audio va en su propia pista para que puedan superponerse.
        p.layers.filter { it.kind == Kind.AUDIO && !it.hidden && it.startMs < p.durationMs }.forEach { a ->
            val item = MediaItem.Builder().setUri(Uri.parse(a.uri))
                .setClippingConfiguration(clipping(a.trimMs, minOf(a.durMs, p.durationMs - a.startMs)))
                .build()
            val seq = EditedMediaItemSequence.Builder().experimentalSetForceAudioTrack(true)
            if (a.startMs > 0) seq.addGap(a.startMs * 1000)
            seq.addItem(EditedMediaItem.Builder(item).setRemoveVideo(true)
                .setEffects(Effects(listOfNotNull<AudioProcessor>(volume(a.volume),
                    if (a.fadeInMs > 0 || a.fadeOutMs > 0 || a.gain.keys.isNotEmpty() || a.gain.base != 1f) FadeProcessor(a.fadeInMs, a.fadeOutMs, minOf(a.durMs, p.durationMs - a.startMs), a.gain) else null), listOf())).build())
            sequences.add(seq.build())
        }
        return Composition.Builder(sequences)
            .experimentalSetForceAudioTrack(true)
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            .build()
    }

    /** Sin capas ni transiciones sobre este clip no hace falta dibujar nada encima. */
    private fun needsOverlay(p: Project, i: Int): Boolean {
        val from = p.clipStart(i) - TRANSITION_MAX
        val to = p.clipStart(i) + p.clips[i].durMs + TRANSITION_MAX
        if (p.clips.any { it.transition != Transition.NONE }) return true
        return p.layers.any { it.kind != Kind.AUDIO && it.startMs < to && it.startMs + it.durMs > from }
    }

    private fun volume(level: Float) = ChannelMixingAudioProcessor().apply {
        for (channels in 1..2) putChannelMixingMatrix(ChannelMixingMatrix.create(channels, 2).scaleBy(level))
    }

    /** Pasa la matriz 4x5 de Android a la matriz 4x4 por columnas de OpenGL. */
    private fun glMatrix(m: FloatArray) = floatArrayOf(
        m[0], m[5], m[10], 0f,
        m[1], m[6], m[11], 0f,
        m[2], m[7], m[12], 0f,
        m[4] / 255f, m[9] / 255f, m[14] / 255f, 1f)

    private fun clipping(from: Long, dur: Long) = MediaItem.ClippingConfiguration.Builder()
        .setStartPositionMs(from).setEndPositionMs(from + dur).build()

    private fun saveGif() {
        val temp = File(context.cacheDir, "export.gif")
        val r = android.media.MediaMetadataRetriever()
        try {
            r.setDataSource(file.absolutePath)
            val length = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            temp.outputStream().buffered().use { out ->
                var gif: Gif? = null
                for (i in 0 until (minOf(length, 15_000) / 100).toInt().coerceAtLeast(1)) {
                    if (cancelled) return
                    val frame = r.getFrameAtTime(i * 100_000L, android.media.MediaMetadataRetriever.OPTION_CLOSEST) ?: continue
                    val g = gif ?: Gif(out, frame.width, frame.height).also { gif = it }
                    g.frame(if (frame.config == Bitmap.Config.ARGB_8888) frame else frame.copy(Bitmap.Config.ARGB_8888, false), 10)
                }
                (gif ?: error("No se pudo leer el video")).end()
            }
            insert(temp, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "Droxm_${System.currentTimeMillis()}.gif",
                "image/gif", "${Environment.DIRECTORY_PICTURES}/DroxmStudio")
        } finally {
            r.release()
            temp.delete()
        }
    }

    private fun saveToGallery() {
        insert(file, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Droxm_${System.currentTimeMillis()}.mp4",
            "video/mp4", "${Environment.DIRECTORY_MOVIES}/DroxmStudio")
        file.delete()
    }

    private fun insert(source: File, collection: Uri, name: String, mime: String, folder: String) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: error("Sin acceso a la galería")
        resolver.openOutputStream(uri)!!.use { out -> source.inputStream().use { it.copyTo(out) } }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        saved = "$folder/$name"
    }
}

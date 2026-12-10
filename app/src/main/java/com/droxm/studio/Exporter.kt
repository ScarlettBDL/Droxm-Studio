package com.droxm.studio

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.media3.common.Effect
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
    private val buffers = Array(2) {
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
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

class Exporter(private val context: Context, private val renderer: Renderer) {
    private var transformer: Transformer? = null
    private val file = File(context.cacheDir, "export.mp4")

    fun start(project: Project, hd: Boolean, onDone: (String?) -> Unit) {
        runCatching {
            file.delete()
            val t = Transformer.Builder(context)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        val error = runCatching { saveToGallery() }.exceptionOrNull()
                        onDone(error?.message)
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        onDone("${exportException.errorCodeName}: ${exportException.cause?.message ?: exportException.message}")
                    }
                })
                .build()
            transformer = t
            t.start(composition(project, hd), file.absolutePath)
        }.onFailure { onDone(it.message ?: "No se pudo exportar") }
    }

    fun progress(): Int {
        val holder = ProgressHolder()
        return if (transformer?.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) holder.progress else 0
    }

    fun cancel() {
        transformer?.cancel()
        transformer = null
    }

    private fun composition(p: Project, hd: Boolean): Composition {
        val width = if (hd) p.ratio.w * 3 / 2 else p.ratio.w
        val height = if (hd) p.ratio.h * 3 / 2 else p.ratio.h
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
            // El color va antes del encuadre para no teñir las bandas negras.
            c.colorMatrix()?.let { video.add(rgbMatrix(it)) }
            if (!c.isImage && c.speed != 1f) {
                video.add(SpeedChangeEffect(c.speed))
                audio.add(SonicAudioProcessor().apply { setSpeed(c.speed) })
            }
            if (!c.isImage && c.volume != 1f) audio.add(volume(c.volume))
            video.add(Presentation.createForWidthAndHeight(width, height, Presentation.LAYOUT_SCALE_TO_FIT))
            video.add(OverlayEffect(listOf<TextureOverlay>(
                LayersOverlay(renderer, p, p.clipStart(i), width, height))))
            val edited = EditedMediaItem.Builder(item.build()).setEffects(Effects(audio, video))
            if (c.isImage) edited.setDurationUs(c.durMs * 1000).setFrameRate(30)
            edited.build()
        }
        val sequences = mutableListOf(EditedMediaItemSequence.Builder().addItems(video).build())
        // Cada audio va en su propia pista para que puedan superponerse.
        p.layers.filter { it.kind == Kind.AUDIO && it.startMs < p.durationMs }.forEach { a ->
            val item = MediaItem.Builder().setUri(Uri.parse(a.uri))
                .setClippingConfiguration(clipping(a.trimMs, minOf(a.durMs, p.durationMs - a.startMs)))
                .build()
            val seq = EditedMediaItemSequence.Builder().experimentalSetForceAudioTrack(true)
            if (a.startMs > 0) seq.addGap(a.startMs * 1000)
            seq.addItem(EditedMediaItem.Builder(item).setRemoveVideo(true)
                .setEffects(Effects(listOf<AudioProcessor>(volume(a.volume)), listOf())).build())
            sequences.add(seq.build())
        }
        return Composition.Builder(sequences)
            .experimentalSetForceAudioTrack(true)
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            .build()
    }

    private fun volume(level: Float) = ChannelMixingAudioProcessor().apply {
        for (channels in 1..2) putChannelMixingMatrix(ChannelMixingMatrix.create(channels, 2).scaleBy(level))
    }

    /** Pasa la matriz 4x5 de Android a la matriz 4x4 por columnas de OpenGL. */
    private fun rgbMatrix(m: FloatArray): RgbMatrix {
        val gl = floatArrayOf(
            m[0], m[5], m[10], 0f,
            m[1], m[6], m[11], 0f,
            m[2], m[7], m[12], 0f,
            m[4] / 255f, m[9] / 255f, m[14] / 255f, 1f)
        return RgbMatrix { _, _ -> gl }
    }

    private fun clipping(from: Long, dur: Long) = MediaItem.ClippingConfiguration.Builder()
        .setStartPositionMs(from).setEndPositionMs(from + dur).build()

    private fun saveToGallery() {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "Droxm_${System.currentTimeMillis()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/DroxmStudio")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: error("Sin acceso a la galería")
        resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        file.delete()
    }
}

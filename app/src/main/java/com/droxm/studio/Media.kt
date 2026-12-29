package com.droxm.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

/** Proceso de video y audio que se hace una vez y queda guardado en un archivo. */

private fun <T> retriever(context: Context, uri: String, use: (MediaMetadataRetriever) -> T): T {
    val r = MediaMetadataRetriever()
    try {
        r.setDataSource(context, Uri.parse(uri))
        return use(r)
    } finally {
        r.release()
    }
}

/** Ancho y alto del video tal como se ve (con su giro aplicado). */
private fun MediaMetadataRetriever.size(): Pair<Int, Int> {
    fun num(key: Int) = extractMetadata(key)?.toIntOrNull() ?: 0
    val w = num(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
    val h = num(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
    val turn = num(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
    return if (turn == 90 || turn == 270) h to w else w to h
}

// --- Video sobre video: cuadros sueltos en disco, iguales en vista previa y exportación ---

const val PIP_FPS = 15
const val PIP_MAX_MS = 20_000L

fun extractFrames(context: Context, uri: String, dir: File, durMs: Long, check: () -> Unit = {}, progress: (Int) -> Unit = {}) {
    dir.mkdirs()
    val count = (durMs * PIP_FPS / 1000).toInt().coerceAtLeast(1)
    retriever(context, uri) { r ->
        var last: Bitmap? = null
        for (i in 0 until count) {
            check()
            val frame = r.getScaledFrameAtTime(i * 1_000_000L / PIP_FPS, MediaMetadataRetriever.OPTION_CLOSEST, 480, 480)
                ?: last ?: error("No se pudo leer el video")
            last = frame
            File(dir, "$i.jpg").outputStream().use { frame.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            progress((i + 1) * 100 / count)
        }
    }
}

/** Vuelve transparente lo que tiene el color [key]; compara solo el tono, así aguanta sombras. */
fun chromaKey(source: Bitmap, key: Int): Bitmap {
    val w = source.width
    val h = source.height
    val pixels = IntArray(w * h)
    source.getPixels(pixels, 0, w, 0, 0, w, h)
    fun cb(c: Int) = -0.169f * Color.red(c) - 0.331f * Color.green(c) + 0.5f * Color.blue(c)
    fun cr(c: Int) = 0.5f * Color.red(c) - 0.419f * Color.green(c) - 0.081f * Color.blue(c)
    val kb = cb(key)
    val kr = cr(key)
    for (i in pixels.indices) {
        val c = pixels[i]
        val db = cb(c) - kb
        val dr = cr(c) - kr
        val keep = ((sqrt(db * db + dr * dr) - 45f) / 35f).coerceIn(0f, 1f)
        if (keep < 1f) pixels[i] = (c and 0x00FFFFFF) or ((Color.alpha(c) * keep).toInt() shl 24)
    }
    return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
}

// --- Invertir un video ---

const val REVERSE_MAX_MS = 15_000L
private const val REVERSE_FPS = 24

/** Guarda en [out] el tramo [fromMs, toMs] del video, de atrás para adelante y sin sonido. */
fun reverseVideo(context: Context, uri: String, fromMs: Long, toMs: Long, out: File, check: () -> Unit = {}, progress: (Int) -> Unit = {}): Pair<Int, Int> =
    retriever(context, uri) { r ->
        val (sw, sh) = r.size()
        require(sw > 0 && sh > 0) { "No se pudo leer el video" }
        val k = minOf(1f, 1280f / maxOf(sw, sh))
        // Los codificadores piden medidas múltiplo de 16.
        val w = ((sw * k).toInt() / 16 * 16).coerceAtLeast(16)
        val h = ((sh * k).toInt() / 16 * 16).coerceAtLeast(16)
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, (w * h * 8).coerceAtLeast(1_000_000))
            setInteger(MediaFormat.KEY_FRAME_RATE, REVERSE_FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        var muxer: MediaMuxer? = null
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val mux = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { muxer = it }
            val count = ((toMs - fromMs) * REVERSE_FPS / 1000).toInt().coerceAtLeast(1)
            val info = MediaCodec.BufferInfo()
            val pixels = IntArray(w * h)
            var track = -1
            var sent = 0
            var done = false
            var last: Bitmap? = null
            var idle = 0
            while (!done) {
                check()
                if (sent <= count) {
                    val index = codec.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val pts = sent * 1_000_000L / REVERSE_FPS
                        if (sent == count) {
                            codec.queueInputBuffer(index, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        } else {
                            val at = toMs * 1000 - (sent + 1) * 1_000_000L / REVERSE_FPS
                            val raw = r.getScaledFrameAtTime(at.coerceAtLeast(fromMs * 1000), MediaMetadataRetriever.OPTION_CLOSEST, w, h)
                            val frame = raw?.let { Bitmap.createScaledBitmap(it, w, h, true) } ?: last ?: error("No se pudo leer el video")
                            last = frame
                            frame.getPixels(pixels, 0, w, 0, 0, w, h)
                            fillYuv(codec.getInputImage(index) ?: error("Codificador no compatible"), pixels, w, h)
                            codec.queueInputBuffer(index, 0, w * h * 3 / 2, pts, 0)
                            progress((sent + 1) * 100 / count)
                        }
                        sent++
                    }
                }
                while (true) {
                    val index = codec.dequeueOutputBuffer(info, if (sent > count) 10_000 else 0)
                    if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = mux.addTrack(codec.outputFormat)
                        mux.start()
                    } else if (index >= 0) {
                        idle = 0
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            mux.writeSampleData(track, codec.getOutputBuffer(index)!!, info)
                        }
                        val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        codec.releaseOutputBuffer(index, false)
                        if (end) { done = true; break }
                    } else {
                        if (sent > count && ++idle > 500) error("El codificador no responde")
                        break
                    }
                }
            }
            mux.stop()
        } finally {
            runCatching { codec.stop() }
            codec.release()
            runCatching { muxer?.release() }
        }
        w to h
    }

private fun fillYuv(image: android.media.Image, pixels: IntArray, w: Int, h: Int) {
    val (yp, up, vp) = image.planes
    for (row in 0 until h) for (col in 0 until w) {
        val c = pixels[row * w + col]
        val r = Color.red(c)
        val g = Color.green(c)
        val b = Color.blue(c)
        yp.buffer.put(row * yp.rowStride + col * yp.pixelStride, (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).toByte())
        if (row % 2 == 0 && col % 2 == 0) {
            up.buffer.put(row / 2 * up.rowStride + col / 2 * up.pixelStride, (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).toByte())
            vp.buffer.put(row / 2 * vp.rowStride + col / 2 * vp.pixelStride, (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).toByte())
        }
    }
}

// --- Audio: leer, limpiar ruido y encontrar el ritmo ---

class Pcm(val samples: ShortArray, val rate: Int)

private const val MAX_AUDIO_S = 600

/** Decodifica la pista de audio a mono de 16 bits. */
fun decodeAudio(context: Context, uri: String, check: () -> Unit = {}): Pcm {
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    try {
        extractor.setDataSource(context, Uri.parse(uri), null)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/")
        } ?: error("Ese archivo no tiene audio")
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val chunks = ArrayList<ShortArray>()
        var total = 0
        fun add(buffer: ByteBuffer) {
            val data = buffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            val mono = ShortArray(data.remaining() / channels)
            for (i in mono.indices) {
                var sum = 0
                repeat(channels) { sum += data.get() }
                mono[i] = (sum / channels).toShort()
            }
            chunks.add(mono)
            total += mono.size
        }
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        if (mime == "audio/raw") {
            val buffer = ByteBuffer.allocateDirect(1 shl 18)
            while (total < rate * MAX_AUDIO_S) {
                check()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                buffer.position(0).limit(size)
                add(buffer)
                buffer.clear()
                extractor.advance()
            }
        } else {
            val decoder = MediaCodec.createDecoderByType(mime).also { codec = it }
            decoder.configure(format, null, null, 0)
            decoder.start()
            val info = MediaCodec.BufferInfo()
            var fed = false
            var idle = 0
            while (total < rate * MAX_AUDIO_S) {
                check()
                if (!fed) {
                    val index = decoder.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val size = extractor.readSampleData(decoder.getInputBuffer(index)!!, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            fed = true
                        } else {
                            decoder.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val index = decoder.dequeueOutputBuffer(info, 10_000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    rate = decoder.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = decoder.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                } else if (index >= 0) {
                    idle = 0
                    val buffer = decoder.getOutputBuffer(index)!!
                    buffer.position(info.offset).limit(info.offset + info.size)
                    add(buffer)
                    val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    decoder.releaseOutputBuffer(index, false)
                    if (end) break
                } else if (fed && ++idle > 200) break
            }
        }
        val all = ShortArray(total)
        var at = 0
        chunks.forEach { it.copyInto(all, at); at += it.size }
        return Pcm(all, rate)
    } finally {
        runCatching { codec?.stop() }
        codec?.release()
        extractor.release()
    }
}

/** Saca el zumbido grave y baja los tramos donde solo se oye el ruido de fondo. */
fun denoise(pcm: Pcm): Pcm {
    val rate = pcm.rate
    val a = 1f / (1f + 2f * Math.PI.toFloat() * 80f / rate)
    val clean = FloatArray(pcm.samples.size)
    var prevIn = 0f
    var prevOut = 0f
    for (i in clean.indices) {
        val x = pcm.samples[i].toFloat()
        prevOut = a * (prevOut + x - prevIn)
        prevIn = x
        clean[i] = prevOut
    }
    val frame = (rate / 100).coerceAtLeast(1)
    val count = (clean.size + frame - 1) / frame
    val level = FloatArray(count) { f ->
        var sum = 0f
        val end = minOf((f + 1) * frame, clean.size)
        for (i in f * frame until end) sum += clean[i] * clean[i]
        sqrt(sum / (end - f * frame))
    }
    // El ruido de fondo se estima con los tramos más callados.
    val floor = level.sortedArray().getOrElse(count / 10) { 0f }
    val threshold = floor * 2.5f + 30f
    val out = ShortArray(clean.size)
    var gain = 1f
    for (i in clean.indices) {
        val target = if (level[i / frame] < threshold) 0.12f else 1f
        // Abre rápido para no comerse las palabras y cierra despacio.
        gain += (target - gain) * if (target > gain) 0.01f else 0.0008f
        out[i] = (clean[i] * gain).toInt().coerceIn(-32768, 32767).toShort()
    }
    return Pcm(out, rate)
}

/** Momentos (ms) donde la energía pega un salto respecto de lo que la rodea. */
fun findBeats(pcm: Pcm): List<Long> {
    val frame = (pcm.rate / 50).coerceAtLeast(1)
    val count = pcm.samples.size / frame
    val energy = FloatArray(count) { f ->
        var sum = 0f
        for (i in f * frame until (f + 1) * frame) sum += abs(pcm.samples[i].toFloat())
        sum / frame
    }
    val rise = FloatArray(count) { if (it == 0) energy[0] else maxOf(energy[it] - energy[it - 1], 0f) }
    val out = mutableListOf<Long>()
    for (i in 0 until count) {
        var sum = 0f
        val from = maxOf(i - 50, 0)
        val to = minOf(i + 50, count - 1)
        for (j in from..to) sum += rise[j]
        val mean = sum / (to - from + 1)
        val peak = rise[i] > mean * 2.5f + 200f && rise[i] >= rise.getOrElse(i - 1) { 0f } && rise[i] >= rise.getOrElse(i + 1) { 0f }
        val ms = i * frame * 1000L / pcm.rate
        if (peak && (out.isEmpty() || ms - out.last() >= 250)) out.add(ms)
    }
    return out
}

fun writeWav(pcm: Pcm, file: File) {
    val n = pcm.samples.size
    val data = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN)
    data.put("RIFF".toByteArray()).putInt(36 + n * 2).put("WAVEfmt ".toByteArray()).putInt(16)
        .putShort(1).putShort(1).putInt(pcm.rate).putInt(pcm.rate * 2).putShort(2).putShort(16)
        .put("data".toByteArray()).putInt(n * 2)
    for (s in pcm.samples) data.putShort(s)
    file.writeBytes(data.array())
}

// --- GIF animado ---

/** GIF89a con paleta fija de 6x7x6 colores y tramado ordenado. */
class Gif(private val out: OutputStream, private val width: Int, private val height: Int) {
    private val bayer = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)

    init {
        out.write("GIF89a".toByteArray())
        word(width); word(height)
        out.write(0xF7); out.write(0); out.write(0)
        for (i in 0 until 256) {
            if (i < 252) {
                out.write(i / 42 * 255 / 5); out.write(i / 6 % 7 * 255 / 6); out.write(i % 6 * 255 / 5)
            } else repeat(3) { out.write(0) }
        }
        // Repetir sin fin.
        out.write(byteArrayOf(0x21, 0xFF.toByte(), 11))
        out.write("NETSCAPE2.0".toByteArray())
        out.write(byteArrayOf(3, 1, 0, 0, 0))
    }

    private fun word(v: Int) { out.write(v and 255); out.write(v shr 8 and 255) }

    fun frame(bitmap: Bitmap, delayCs: Int) {
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val index = ByteArray(pixels.size)
        for (i in pixels.indices) {
            val c = pixels[i]
            val d = (bayer[(i / width % 4) * 4 + i % width % 4] + 0.5f) / 16f - 0.5f
            fun level(v: Int, levels: Int) = (v * (levels - 1) / 255f + d + 0.5f).toInt().coerceIn(0, levels - 1)
            index[i] = (level(Color.red(c), 6) * 42 + level(Color.green(c), 7) * 6 + level(Color.blue(c), 6)).toByte()
        }
        out.write(byteArrayOf(0x21, 0xF9.toByte(), 4, 0))
        word(delayCs)
        out.write(0); out.write(0)
        out.write(0x2C); word(0); word(0); word(width); word(height); out.write(0)
        compress(index)
    }

    /** LZW con códigos de 9 a 12 bits, en bloques de hasta 255 bytes. */
    private fun compress(data: ByteArray) {
        out.write(8)
        val block = ByteArray(255)
        var used = 0
        var bits = 0
        var buffer = 0
        var size = 9
        var next = 258
        val table = HashMap<Int, Int>(8192)
        fun flush() {
            if (used > 0) { out.write(used); out.write(block, 0, used); used = 0 }
        }
        fun emit(code: Int) {
            buffer = buffer or (code shl bits)
            bits += size
            while (bits >= 8) {
                block[used++] = buffer.toByte()
                if (used == 255) flush()
                buffer = buffer ushr 8
                bits -= 8
            }
        }
        emit(256)
        var prefix = data[0].toInt() and 255
        for (i in 1 until data.size) {
            val k = data[i].toInt() and 255
            val key = (prefix shl 8) or k
            val found = table[key]
            if (found != null) { prefix = found; continue }
            emit(prefix)
            if (next < 4096) {
                table[key] = next
                if (next == (1 shl size) && size < 12) size++
                next++
            } else {
                emit(256)
                table.clear()
                size = 9
                next = 258
            }
            prefix = k
        }
        emit(prefix)
        emit(257)
        if (bits > 0) { block[used++] = buffer.toByte() }
        flush()
        out.write(0)
    }

    fun end() { out.write(0x3B) }
}

// --- Audio inteligente ---

/** Tramos (ms) donde hay sonido; los silencios de menos de [minSilenceMs] no se cortan. */
fun soundRanges(pcm: Pcm, minSilenceMs: Long = 500, padMs: Long = 100): List<LongRange> {
    val frame = (pcm.rate / 50).coerceAtLeast(1)
    val count = pcm.samples.size / frame
    if (count == 0) return emptyList()
    val level = FloatArray(count) { f ->
        var sum = 0f
        for (i in f * frame until (f + 1) * frame) sum += pcm.samples[i].toFloat() * pcm.samples[i]
        sqrt(sum / frame)
    }
    val sorted = level.sortedArray()
    // Por encima del ruido de fondo, pero sin pasar de una fracción de lo más fuerte.
    val threshold = minOf(maxOf(sorted[count / 10] * 3f, 150f), maxOf(sorted[count - 1] * 0.25f, 150f))
    val total = pcm.samples.size * 1000L / pcm.rate
    val out = mutableListOf<LongRange>()
    for (f in 0 until count) {
        if (level[f] < threshold) continue
        val from = (f * frame * 1000L / pcm.rate - padMs).coerceAtLeast(0)
        val to = ((f + 1) * frame * 1000L / pcm.rate + padMs).coerceAtMost(total)
        val last = out.lastOrNull()
        if (last != null && from - last.last < minSilenceMs) out[out.lastIndex] = last.first..maxOf(to, last.last)
        else out.add(from..to)
    }
    return out
}

/** Sube o baja todo para que el pico quede cerca del máximo. */
fun normalize(pcm: Pcm): Pcm {
    var peak = 1
    for (s in pcm.samples) peak = maxOf(peak, abs(s.toInt()))
    val gain = minOf(0.95f * 32767 / peak, 8f)
    return Pcm(ShortArray(pcm.samples.size) { (pcm.samples[it] * gain).toInt().coerceIn(-32768, 32767).toShort() }, pcm.rate)
}

/** Baja a [level] los tramos [voice] (ms del mismo archivo), con entrada y salida suaves. */
fun duck(pcm: Pcm, voice: List<LongRange>, level: Float): Pcm {
    val out = ShortArray(pcm.samples.size)
    val step = 1f / (pcm.rate * 0.15f)
    var gain = 1f
    var next = 0
    for (i in out.indices) {
        val ms = i * 1000L / pcm.rate
        while (next < voice.size && voice[next].last < ms) next++
        val target = if (next < voice.size && ms >= voice[next].first) level else 1f
        gain = if (target < gain) maxOf(gain - step, target) else minOf(gain + step, target)
        out[i] = (pcm.samples[i] * gain).toInt().toShort()
    }
    return Pcm(out, pcm.rate)
}

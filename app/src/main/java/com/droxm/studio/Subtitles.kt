package com.droxm.studio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipInputStream

enum class Lang(val label: String, val model: String, val mb: Int) {
    ES("Español", "vosk-model-small-es-0.42", 39),
    EN("Inglés", "vosk-model-small-en-us-0.15", 40),
    PT("Portugués", "vosk-model-small-pt-0.3", 31),
}

/** Tramo de un archivo y dónde cae en la línea de tiempo. */
data class Source(val uri: String, val fromMs: Long, val toMs: Long, val atMs: Long, val speed: Float)

private const val RATE = 16_000

/** Reconocimiento de voz en el celular (Vosk). Solo se usa internet para bajar el idioma una vez. */
object Transcriber {
    fun installed(context: Context, lang: Lang) = File(context.filesDir, "voces/${lang.model}.ok").exists()

    fun run(
        context: Context, lang: Lang, sources: List<Source>, check: () -> Unit = {}, status: (String) -> Unit,
    ): List<Word> {
        val dir = download(context, lang, check, status)
        status("Escuchando…")
        val words = mutableListOf<Word>()
        Model(dir.absolutePath).use { model ->
            sources.forEachIndexed { i, source ->
                val label = if (sources.size > 1) "Escuchando ${i + 1} de ${sources.size}…" else "Escuchando…"
                for (w in transcribe(context, model, source, check) { status("$label $it%") }) {
                    // De tiempo del archivo a tiempo de la línea.
                    val start = source.atMs + ((w.startMs - source.fromMs) / source.speed).toLong()
                    val end = source.atMs + ((w.endMs - source.fromMs) / source.speed).toLong()
                    words.add(Word(w.text, start.coerceAtLeast(0), end.coerceAtLeast(start + 50)))
                }
            }
        }
        return words.sortedBy { it.startMs }
    }

    private fun download(context: Context, lang: Lang, check: () -> Unit, status: (String) -> Unit): File {
        val root = File(context.filesDir, "voces").apply { mkdirs() }
        val dir = File(root, lang.model)
        val ok = File(root, "${lang.model}.ok")
        if (ok.exists()) return dir
        dir.deleteRecursively()
        val zip = File(root, "${lang.model}.zip")
        status("Descargando idioma (${lang.mb} MB)…")
        val http = URL("https://alphacephei.com/vosk/models/${lang.model}.zip").openConnection() as HttpURLConnection
        http.connectTimeout = 20_000
        http.readTimeout = 30_000
        try {
            require(http.responseCode == 200) { "El servidor respondió ${http.responseCode}" }
            val total = http.contentLengthLong
            http.inputStream.use { input ->
                zip.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    var shown = -1L
                    while (true) {
                        check()
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        done += n
                        val percent = if (total > 0) done * 100 / total else -1
                        if (percent != shown) { shown = percent; status("Descargando idioma… $percent%") }
                    }
                }
            }
            status("Instalando idioma…")
            ZipInputStream(zip.inputStream().buffered()).use { input ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    val file = File(root, entry.name)
                    // El zip no puede escribir fuera de su carpeta.
                    require(file.canonicalPath.startsWith(root.canonicalPath + File.separator)) { "Zip inválido" }
                    if (entry.isDirectory) file.mkdirs() else {
                        file.parentFile?.mkdirs()
                        file.outputStream().use { input.copyTo(it) }
                    }
                }
            }
            ok.createNewFile()
        } finally {
            http.disconnect()
            zip.delete()
        }
        return dir
    }

    /** Palabras con tiempos del archivo original. */
    private fun transcribe(
        context: Context, model: Model, source: Source, check: () -> Unit, progress: (Int) -> Unit,
    ): List<Word> {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        val words = mutableListOf<Word>()
        try {
            extractor.setDataSource(context, Uri.parse(source.uri), null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return words
            var format = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            extractor.seekTo(source.fromMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            Recognizer(model, RATE.toFloat()).use { recognizer ->
                recognizer.setWords(true)
                var offset = -1L
                var phase = 0.0
                var shown = -1

                fun parse(json: String) {
                    val result = JSONObject(json).optJSONArray("result") ?: return
                    for (i in 0 until result.length()) {
                        val w = result.getJSONObject(i)
                        words.add(Word(w.getString("word"), offset + (w.getDouble("start") * 1000).toLong(),
                            offset + (w.getDouble("end") * 1000).toLong()))
                    }
                }

                /** Mezcla a mono, baja a 16 kHz y entrega al reconocedor. */
                fun feed(data: ByteBuffer, timeUs: Long) {
                    val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    val float = format.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        format.getInteger(MediaFormat.KEY_PCM_ENCODING) == android.media.AudioFormat.ENCODING_PCM_FLOAT
                    val buffer = data.order(ByteOrder.nativeOrder())
                    val frames = buffer.remaining() / (channels * if (float) 4 else 2)
                    val start = buffer.position()
                    fun sample(frame: Int): Float {
                        var sum = 0f
                        for (c in 0 until channels) {
                            sum += if (float) buffer.getFloat(start + (frame * channels + c) * 4) * 32767
                            else buffer.getShort(start + (frame * channels + c) * 2).toFloat()
                        }
                        return sum / channels
                    }
                    val step = rate.toDouble() / RATE
                    val out = ShortArray((frames / step).toInt() + 2)
                    var n = 0
                    while (phase < frames) {
                        val frameUs = timeUs + (phase * 1_000_000 / rate).toLong()
                        if (frameUs >= source.fromMs * 1000 && frameUs < source.toMs * 1000) {
                            if (offset < 0) offset = frameUs / 1000
                            // Promedio de las muestras que se juntan, para no meter ruido.
                            val a = phase.toInt()
                            val b = (phase + step).toInt().coerceIn(a + 1, frames)
                            var sum = 0f
                            for (f in a until b) sum += sample(f)
                            out[n++] = (sum / (b - a)).toInt().coerceIn(-32768, 32767).toShort()
                        }
                        phase += step
                    }
                    phase -= frames
                    if (n > 0 && recognizer.acceptWaveForm(out, n)) parse(recognizer.result)
                    val span = (source.toMs - source.fromMs).coerceAtLeast(1)
                    val percent = ((timeUs / 1000 - source.fromMs) * 100 / span).toInt().coerceIn(0, 100)
                    if (percent != shown) { shown = percent; progress(percent) }
                }

                if (mime == "audio/raw") {
                    val buffer = ByteBuffer.allocate(256 * 1024)
                    while (true) {
                        check()
                        buffer.clear()
                        val size = extractor.readSampleData(buffer, 0)
                        val time = extractor.sampleTime
                        if (size < 0 || time >= source.toMs * 1000) break
                        buffer.position(0).limit(size)
                        feed(buffer, time)
                        extractor.advance()
                    }
                } else {
                    val decoder = MediaCodec.createDecoderByType(mime)
                    codec = decoder
                    decoder.configure(format, null, null, 0)
                    decoder.start()
                    val info = MediaCodec.BufferInfo()
                    var inputDone = false
                    var idle = 0
                    while (idle < 500) {
                        check()
                        if (!inputDone) {
                            val index = decoder.dequeueInputBuffer(5_000)
                            if (index >= 0) {
                                val size = extractor.readSampleData(decoder.getInputBuffer(index)!!, 0)
                                val time = extractor.sampleTime
                                if (size < 0 || time >= source.toMs * 1000) {
                                    decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputDone = true
                                } else {
                                    decoder.queueInputBuffer(index, 0, size, time, 0)
                                    extractor.advance()
                                }
                            }
                        }
                        val index = decoder.dequeueOutputBuffer(info, 5_000)
                        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) format = decoder.outputFormat
                        if (index >= 0) {
                            idle = 0
                            if (info.size > 0) {
                                val data = decoder.getOutputBuffer(index)!!
                                data.position(info.offset).limit(info.offset + info.size)
                                feed(data.slice(), info.presentationTimeUs)
                            }
                            decoder.releaseOutputBuffer(index, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                        } else idle++
                    }
                }
                parse(recognizer.finalResult)
            }
        } finally {
            runCatching { codec?.stop() }
            codec?.release()
            extractor.release()
        }
        return words
    }
}

package com.droxm.studio

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Archivos del celular, voz sintetizada, fuentes y estilos guardados. */

/** Permisos para ver la galería, según la versión de Android. */
val MEDIA_PERMISSIONS: Array<String> =
    if (Build.VERSION.SDK_INT >= 33) listOfNotNull(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_AUDIO,
        if (Build.VERSION.SDK_INT >= 34) Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED else null).toTypedArray()
    else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

fun canReadMedia(context: Context) =
    MEDIA_PERMISSIONS.any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

class MediaItemInfo(
    val id: String, val name: String, val uri: Uri, val durationMs: Long, val width: Int, val height: Int, val added: Long,
)

private fun collection(type: String): Uri = when (type) {
    "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    "image" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    else -> error("type: usá video, image o audio")
}

/** Lo más nuevo primero. */
fun listMedia(context: Context, type: String, search: String, limit: Int, offset: Int): List<MediaItemInfo> {
    val base = collection(type)
    val columns = mutableListOf("_id", "_display_name", "date_added")
    if (type != "audio") columns += listOf("width", "height")
    if (type != "image") columns += "duration"
    val out = mutableListOf<MediaItemInfo>()
    context.contentResolver.query(base, columns.toTypedArray(),
        if (search.isBlank()) null else "_display_name LIKE ?",
        if (search.isBlank()) null else arrayOf("%$search%"), "date_added DESC, _id DESC")?.use { c ->
        if (!c.moveToPosition(offset)) return out
        do {
            fun num(name: String) = c.getColumnIndex(name).let { if (it < 0) 0L else c.getLong(it) }
            val id = num("_id")
            out += MediaItemInfo("$type:$id", c.getString(c.getColumnIndexOrThrow("_display_name")).orEmpty(),
                ContentUris.withAppendedId(base, id), num("duration"), num("width").toInt(), num("height").toInt(), num("date_added"))
        } while (out.size < limit && c.moveToNext())
    }
    return out
}

/** Convierte un id de [listMedia] ("video:12") en tipo y dirección. */
fun mediaUri(id: String): Pair<String, Uri> {
    val type = id.substringBefore(':')
    val number = id.substringAfter(':').toLongOrNull() ?: error("Id de galería no válido: $id")
    return type to ContentUris.withAppendedId(collection(type), number)
}

/** Lee [text] en voz alta a un archivo WAV. Se llama fuera del hilo de la pantalla. */
fun speak(context: Context, text: String, locale: Locale, out: File) {
    val ready = CountDownLatch(1)
    var status = TextToSpeech.ERROR
    val tts = TextToSpeech(context) { status = it; ready.countDown() }
    try {
        require(ready.await(10, TimeUnit.SECONDS) && status == TextToSpeech.SUCCESS) { "El celular no tiene un motor de voz disponible" }
        require(tts.setLanguage(locale) >= TextToSpeech.LANG_AVAILABLE) { "El motor de voz no tiene ese idioma instalado" }
        val done = CountDownLatch(1)
        var failed = false
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) = done.countDown()
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { failed = true; done.countDown() }
        })
        require(tts.synthesizeToFile(text, null, out, "voz") == TextToSpeech.SUCCESS) { "No se pudo generar la voz" }
        require(done.await(60, TimeUnit.SECONDS) && !failed && out.length() > 44) { "No se pudo generar la voz" }
    } finally {
        tts.shutdown()
    }
}

private const val MAX_FONT = 5 * 1024 * 1024

fun fontsDir(context: Context) = File(context.filesDir, "fonts").apply { mkdirs() }

/** Guarda una fuente TTF u OTF después de comprobar que lo sea. */
fun saveFont(context: Context, name: String, bytes: ByteArray): File {
    require(bytes.size in 100..MAX_FONT) { "La fuente tiene que pesar menos de 5 MB" }
    val magic = String(bytes, 0, 4, Charsets.ISO_8859_1)
    require(magic == "\u0000\u0001\u0000\u0000" || magic == "OTTO" || magic == "true" || magic == "ttcf") { "No es un archivo TTF u OTF" }
    val clean = name.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().take(40).ifBlank { "fuente" }
    val file = File(fontsDir(context), "$clean.ttf")
    val temp = File(context.cacheDir, "fuente.tmp").apply { writeBytes(bytes) }
    require(Typeface.Builder(temp).build() != null) { "La fuente está dañada" }
    temp.copyTo(file, overwrite = true)
    temp.delete()
    return file
}

fun downloadFont(context: Context, url: String, name: String): File {
    require(url.startsWith("https://")) { "La dirección tiene que empezar con https://" }
    val http = URL(url).openConnection() as HttpURLConnection
    http.connectTimeout = 15_000
    http.readTimeout = 20_000
    try {
        require(http.responseCode == 200) { "El servidor respondió ${http.responseCode}" }
        val out = java.io.ByteArrayOutputStream()
        http.inputStream.use { input ->
            val buffer = ByteArray(16 * 1024)
            while (out.size() <= MAX_FONT) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
            }
        }
        return saveFont(context, name, out.toByteArray())
    } finally {
        http.disconnect()
    }
}

/** Estilos con nombre (color, letra, efecto, animaciones y logo) que sirven en cualquier proyecto. */
class Styles(context: Context) {
    private val prefs = context.getSharedPreferences("styles", 0)

    fun names(): List<String> = prefs.all.keys.sorted()

    fun save(name: String, l: Layer) {
        prefs.edit().putString(name, JSONObject().put("color", l.color).put("highlight", l.highlight)
            .put("font", l.font.name).put("fontUri", l.fontUri).put("fx", l.fx.name)
            .put("in", l.animIn.name).put("out", l.animOut.name).put("align", l.align.name)
            .put("spacing", l.spacing.toDouble()).put("corner", l.corner.toDouble())
            .put("effects", org.json.JSONArray(l.effects.map { it.json() })).put("blend", l.blend.name)
            .put("textAnim", l.textAnim.name).put("tracking", l.tracking.toDouble())
            .put("logo", if (l.kind == Kind.IMAGE) l.uri else "").toString()).apply()
    }

    fun get(name: String): JSONObject? = prefs.getString(name, null)?.let { JSONObject(it) }

    fun apply(style: JSONObject, l: Layer) = l.copy(
        color = style.getInt("color"), highlight = style.getInt("highlight"),
        font = Font.valueOf(style.getString("font")), fontUri = style.getString("fontUri"), fx = Fx.valueOf(style.getString("fx")),
        animIn = Anim.valueOf(style.getString("in")), animOut = Anim.valueOf(style.getString("out")),
        align = Align.valueOf(style.getString("align")), spacing = style.getDouble("spacing").toFloat(),
        corner = style.getDouble("corner").toFloat(),
        effects = style.optJSONArray("effects")?.let { a -> (0 until a.length()).mapNotNull { effectFrom(a.getJSONObject(it)) } } ?: l.effects,
        blend = Blend.entries.find { it.name == style.optString("blend") } ?: l.blend,
        textAnim = TextAnim.entries.find { it.name == style.optString("textAnim") } ?: l.textAnim,
        tracking = style.optDouble("tracking", l.tracking.toDouble()).toFloat())
}

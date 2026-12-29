package com.droxm.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.log10
import kotlin.math.sqrt

/** Herramientas para revisar un video sin verlo correr: momentos clave, papel cebolla, avisos y audio. */

private fun seconds(ms: Long) = String.format(Locale.US, "%.2f", ms / 1000.0)

/** Cortes, entradas, salidas y mitad de cada transición, con su motivo. */
fun keyMoments(p: Project): List<Pair<Long, String>> {
    val out = sortedMapOf<Long, String>()
    fun add(t: Long, why: String) {
        val at = t.coerceIn(0, p.durationMs - 1)
        if (out.keys.none { kotlin.math.abs(it - at) < 100 }) out[at] = why
    }
    var cut = 0L
    p.clips.forEachIndexed { i, c ->
        if (i > 0) add(cut, if (c.transition == Transition.NONE) "corte" else "transición")
        cut += c.durMs
    }
    add(0, "inicio")
    add(p.durationMs - 1, "final")
    for (l in p.layers) {
        if (l.kind == Kind.AUDIO || l.hidden) continue
        add(l.startMs + minOf(150, l.durMs / 3), "entra ${l.id}")
        add(l.startMs + l.durMs / 2, "medio ${l.id}")
        add(l.endMs - minOf(150, l.durMs / 3), "sale ${l.id}")
    }
    return out.entries.map { it.key to it.value }
}

/** Grilla de cuadros rotulados. */
fun contactSheet(cells: List<Pair<String, Bitmap>>, cellW: Int, ratio: Ratio): Bitmap {
    val cellH = cellW * ratio.h / ratio.w
    val cols = minOf(cells.size, if (ratio.w > ratio.h) 3 else 4)
    val rows = (cells.size + cols - 1) / cols
    val sheet = Bitmap.createBitmap(cols * (cellW + 4), rows * (cellH + 24), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(sheet)
    canvas.drawColor(Color.rgb(32, 32, 40))
    val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 16f }
    cells.forEachIndexed { i, (name, bitmap) ->
        val x = (i % cols) * (cellW + 4f)
        val y = (i / cols) * (cellH + 24f)
        canvas.drawBitmap(bitmap, null, RectF(x, y + 22, x + cellW, y + 22 + cellH), Paint(Paint.FILTER_BITMAP_FLAG))
        canvas.drawText(name, x + 4, y + 17, label)
    }
    return sheet
}

/** Varios instantes superpuestos y, encima, el recorrido de cada capa animada. */
fun onionSkin(p: Project, from: Long, to: Long, count: Int, frame: (Long) -> Bitmap): Bitmap {
    val times = (0 until count).map { (from + (to - from) * it / (count - 1)).coerceAtMost(p.durationMs - 1) }
    var out: Bitmap? = null
    times.forEachIndexed { i, t ->
        val bitmap = frame(t)
        val base = out
        // Con opacidad 1/(n+1) queda el promedio de todos.
        if (base == null) out = bitmap
        else Canvas(base).drawBitmap(bitmap, 0f, 0f, Paint().apply { alpha = 255 / (i + 1) })
    }
    val result = out!!
    val canvas = Canvas(result)
    val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 4f; textSize = 28f }
    val colors = intArrayOf(Color.CYAN, Color.MAGENTA, Color.GREEN, Color.YELLOW)
    var used = 0
    for (l in p.layers) {
        if (l.x.keys.isEmpty() && l.y.keys.isEmpty()) continue
        line.color = colors[used++ % colors.size]
        var last: Pair<Float, Float>? = null
        for (step in 0..40) {
            val t = from + (to - from) * step / 40
            if (t < l.startMs || t >= l.endMs) continue
            val here = l.x.at(t - l.startMs) * result.width to l.y.at(t - l.startMs) * result.height
            last?.let { canvas.drawLine(it.first, it.second, here.first, here.second, line) }
            if (step % 8 == 0) canvas.drawCircle(here.first, here.second, 8f, line)
            last = here
        }
        last?.let { canvas.drawText("${l.id}", it.first + 10, it.second, line) }
    }
    return result
}

/** Textos cortados, tapados por los botones de TikTok/Reels o superpuestos entre sí. */
fun layoutWarnings(p: Project, renderer: Renderer): List<String> {
    val w = p.ratio.w.toFloat()
    val h = p.ratio.h.toFloat()
    val texts = p.layers.filter { (it.kind == Kind.TEXT || it.kind == Kind.SUBS) && !it.hidden }
    val found = LinkedHashMap<String, String>()
    fun times(l: Layer) = listOf(minOf(600, l.durMs / 2), l.durMs / 2, maxOf(l.durMs - 600, l.durMs / 2))
        .map { l.startMs + it.coerceIn(0, maxOf(l.durMs - 1, 0)) }.distinct()
    fun name(l: Layer) = if (l.kind == Kind.SUBS) "subtítulos ${l.id}" else "texto ${l.id} «${l.text.take(24)}»"
    fun warn(key: String, t: Long, message: String) {
        found.getOrPut(key) { "A los ${seconds(t)} s: $message" }
    }
    for (l in texts) for (t in times(l)) {
        val box = renderer.screenBox(l, t, p, w, h)
        if (box.isEmpty) continue
        val subs = l.kind == Kind.SUBS
        if (box.top < 0 || box.bottom > h || (!subs && (box.left < 0 || box.right > w)))
            warn("cut${l.id}", t, "${name(l)} se sale de la pantalla")
        else if (p.ratio == Ratio.VERTICAL && (box.top < h * SAFE_TOP || box.bottom > h * (1 - SAFE_BOTTOM) ||
                (!subs && (box.left < w * SAFE_LEFT || box.right > w * (1 - SAFE_RIGHT)))))
            warn("safe${l.id}", t, "${name(l)} queda donde TikTok y Reels ponen sus botones")
        for (other in texts) {
            if (other.id <= l.id || !other.visibleAt(t)) continue
            val b = renderer.screenBox(other, t, p, w, h)
            val both = RectF()
            if (!both.setIntersect(box, b)) continue
            val smallest = minOf(box.width() * box.height(), b.width() * b.height())
            if (both.width() * both.height() > smallest * 0.08f) warn("over${l.id}-${other.id}", t, "${name(l)} y ${name(other)} se pisan")
        }
    }
    return found.values.toList()
}

/** Achica o parte en renglones un texto para que no pase de [fraction] del ancho. */
fun fitText(l: Layer, p: Project, renderer: Renderer, fraction: Float): Layer {
    if (l.kind != Kind.TEXT || l.text.isBlank()) return l
    val width = p.ratio.w.toFloat()
    val max = width * fraction
    var scale = l.scale.base
    repeat(40) {
        fun size(line: String) = renderer.textWidth(l, line, width * 0.09f * scale)
        val lines = mutableListOf<String>()
        for (paragraph in l.text.split('\n')) {
            var line = ""
            for (word in paragraph.split(' ').filter { it.isNotEmpty() }) {
                val grown = if (line.isEmpty()) word else "$line $word"
                if (line.isNotEmpty() && size(grown) > max) { lines.add(line); line = word } else line = grown
            }
            lines.add(line)
        }
        if (lines.size <= 6 && lines.all { size(it) <= max } || scale <= 0.15f)
            return l.copy(text = lines.joinToString("\n"), scale = l.scale.copy(base = scale))
        scale *= 0.92f
    }
    return l
}

private class SoundSource(val name: String, val from: Long, val to: Long, val level: (Long) -> Float)

/** Niveles de audio en el tiempo, avisos y una imagen de la forma de onda con cortes y textos. */
fun audioReport(context: Context, p: Project): Pair<JSONObject, Bitmap> {
    val step = 100L
    val cache = HashMap<String, Pcm?>()
    fun pcm(uri: String) = cache.getOrPut(uri) { runCatching { decodeAudio(context, uri) }.getOrNull() }
    fun rms(pcm: Pcm, at: Long): Float {
        val start = (at * pcm.rate / 1000).toInt()
        val end = minOf(pcm.samples.size, start + (step * pcm.rate / 1000).toInt())
        if (start < 0 || start >= end) return 0f
        var sum = 0.0
        for (i in start until end) sum += pcm.samples[i].toDouble() * pcm.samples[i]
        return (sqrt(sum / (end - start)) / 32768).toFloat()
    }
    val sources = mutableListOf<SoundSource>()
    var cut = 0L
    for (c in p.clips) {
        val begin = cut
        cut += c.durMs
        if (c.isImage || c.volume <= 0f) continue
        val sound = pcm(c.uri) ?: continue
        sources.add(SoundSource("video ${c.id}", begin, cut) { t -> rms(sound, c.trimMs + ((t - begin) * c.speed).toLong()) * c.volume })
    }
    for (l in p.layers) {
        if (l.kind != Kind.AUDIO || l.hidden) continue
        val sound = pcm(l.uri) ?: continue
        sources.add(SoundSource("audio ${l.id}", l.startMs, minOf(l.endMs, p.durationMs)) { t ->
            rms(sound, l.trimMs + t - l.startMs) * l.volume * l.fadeGain(t - l.startMs) * l.gain.at(t - l.startMs)
        })
    }
    val count = (p.durationMs / step).toInt().coerceAtLeast(1)
    val mix = FloatArray(count)
    val crowded = BooleanArray(count)
    val loud = BooleanArray(count)
    val quiet = BooleanArray(count)
    for (i in 0 until count) {
        val t = i * step
        val levels = sources.filter { t >= it.from && t < it.to }.map { it.level(t) }
        mix[i] = sqrt(levels.sumOf { (it * it).toDouble() }).toFloat()
        crowded[i] = levels.count { it > 0.04f } >= 2
        loud[i] = mix[i] > 0.45f
        quiet[i] = mix[i] < 0.006f
    }
    fun ranges(flags: BooleanArray, minSteps: Int): JSONArray {
        val out = JSONArray()
        var start = -1
        for (i in 0..flags.size) {
            val on = i < flags.size && flags[i]
            if (on && start < 0) start = i
            if (!on && start >= 0) {
                if (i - start >= minSteps) out.put("${seconds(start * step)}-${seconds(i * step)} s")
                start = -1
            }
        }
        return out
    }
    fun db(v: Float) = if (v <= 0.001f) -60 else (20 * log10(v)).toInt()
    val levels = JSONArray((0 until count step 5).map { i -> db((i until minOf(i + 5, count)).maxOf { mix[it] }) })
    val report = JSONObject()
        .put("sources", JSONArray(sources.map { "${it.name}: ${seconds(it.from)}-${seconds(it.to)} s" }))
        .put("level_db_every_half_second", levels)
        .put("overlapping_sounds", ranges(crowded, 3))
        .put("too_loud", ranges(loud, 2))
        .put("silences", ranges(quiet, 10))

    val width = 1200f
    val image = Bitmap.createBitmap(width.toInt(), 300, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(image)
    canvas.drawColor(Color.rgb(24, 24, 32))
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 18f }
    fun x(t: Long) = t * width / p.durationMs
    for (i in 0 until count) {
        paint.color = if (crowded[i]) Color.rgb(255, 90, 90) else Color.rgb(120, 200, 255)
        val half = (mix[i] * 2.5f).coerceIn(0.01f, 1f) * 90
        canvas.drawRect(x(i * step), 110 - half, x((i + 1) * step) - 1, 110 + half, paint)
    }
    paint.color = Color.WHITE
    var at = 0L
    for (c in p.clips) {
        canvas.drawRect(x(at), 0f, x(at) + 2, 210f, paint)
        canvas.drawText(seconds(at), x(at) + 4, 18f, paint)
        at += c.durMs
    }
    p.layers.filter { it.kind == Kind.TEXT || it.kind == Kind.SUBS }.forEachIndexed { i, l ->
        val y = 220f + (i % 3) * 26
        paint.color = Color.rgb(250, 204, 21)
        canvas.drawRect(x(l.startMs), y, x(l.endMs), y + 4, paint)
        canvas.drawText(if (l.kind == Kind.SUBS) "subtítulos" else l.text.replace('\n', ' ').take(20), x(l.startMs), y + 22, paint)
    }
    return report to image
}

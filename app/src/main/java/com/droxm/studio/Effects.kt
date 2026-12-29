package com.droxm.studio

import android.graphics.*
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

/** Efectos de video. Cada uno combina movimiento, color y/o un dibujo encima: igual en vista previa y exportación. */
enum class VideoFx(val label: String, val group: String) {
    SHAKE("Shake", "Movimiento"), PUNCH("Zoom golpe", "Movimiento"), TREMBLE("Temblor", "Movimiento"),
    PULSE("Latido", "Movimiento"), SWING("Balanceo", "Movimiento"), SPIN("Giro", "Movimiento"),
    FLASH("Flash", "Luz"), SPARK("Destellos", "Luz"), LEAK("Fuga de luz", "Luz"), VIGNETTE("Viñeta", "Luz"),
    GLITCH("Glitch", "Retro"), VHS("VHS", "Retro"), GRAIN("Grano", "Retro"), SCAN("Líneas", "Retro"), CINEMA("Cine", "Retro"),
    INVERT("Invertir", "Color"), DUOTONE("Duotono", "Color"), MONO("B/N", "Color"), RAINBOW("Arcoíris", "Color"),
    FLIP3D("Giro 3D", "3D"), ROLL3D("Voltereta 3D", "3D"), SWING3D("Vaivén 3D", "3D"), FLOAT3D("Flotar 3D", "3D"),
    TILT3D("Piso 3D", "3D"), DOOR3D("Entrada 3D", "3D");
}

/** Márgenes (fracción de la pantalla) que tapan los botones de TikTok y Reels. */
const val SAFE_TOP = 0.11f
const val SAFE_BOTTOM = 0.20f
const val SAFE_LEFT = 0.06f
const val SAFE_RIGHT = 0.14f

/** Cómo se mueve el cuadro: escala, desplazamiento (fracción del ancho y alto) y giro en grados. */
data class Geom(val scale: Float = 1f, val dx: Float = 0f, val dy: Float = 0f, val turn: Float = 0f)

private fun Project.fxAt(t: Long) = layers.filter { it.kind == Kind.FX && it.visibleAt(t) }

fun Project.geomAt(t: Long): Geom {
    var g = Geom()
    for (l in fxAt(t)) {
        val a = l.amount
        val s = (t - l.startMs) / 1000f
        fun wave(hz: Float) = sin(s * hz * 2 * PI.toFloat())
        g = when (l.videoFx) {
            VideoFx.SHAKE -> g.copy(scale = g.scale * (1 + 0.12f * a), dx = g.dx + wave(9f) * 0.04f * a, dy = g.dy + wave(7f) * 0.025f * a)
            VideoFx.PUNCH -> (1 - (s * 2) % 1f).let { g.copy(scale = g.scale * (1 + it * it * 0.35f * a)) }
            VideoFx.TREMBLE -> g.copy(scale = g.scale * (1 + 0.04f * a), dx = g.dx + wave(23f) * 0.012f * a, dy = g.dy + wave(17f) * 0.012f * a)
            VideoFx.PULSE -> g.copy(scale = g.scale * (1 + abs(wave(1f)) * 0.18f * a))
            VideoFx.SWING -> g.copy(scale = g.scale * (1 + 0.25f * a), turn = g.turn + wave(0.6f) * 8f * a)
            VideoFx.SPIN -> g.copy(turn = g.turn + (s * 180f * a) % 360f)
            VideoFx.GLITCH -> if ((s * 8).toInt() % 3 == 0) g.copy(dx = g.dx + wave(31f) * 0.05f * a) else g
            else -> g
        }
    }
    // Transiciones que mueven el video: la mitad antes del corte y la mitad después.
    var cut = 0L
    for (c in clips) {
        if (c.transition.moves && cut > 0 && abs(t - cut) < c.transMs) {
            val after = t >= cut
            val cover = Ease.IN.apply(1f - abs(t - cut) / c.transMs.toFloat())
            g = when (c.transition) {
                Transition.ZOOM -> g.copy(scale = g.scale * (1f + cover * if (after) -0.4f else 1.2f))
                Transition.SLIDE -> g.copy(dx = g.dx + cover * if (after) 1f else -1f)
                else -> g.copy(dx = g.dx + cover * if (after) 1.6f else -1.6f, scale = g.scale * (1f + cover * 0.5f),
                    turn = g.turn + cover * if (after) -8f else 8f)
            }
        }
        cut += c.durMs
    }
    return cameraAt(t)?.apply(g, ratio.h.toFloat() / ratio.w) ?: g
}

/** Color del clip más el de los efectos activos; null si no cambia nada. */
fun Project.colorAt(clip: Clip, t: Long): FloatArray? {
    val base = clip.colorMatrix()
    val fx = fxAt(t).filter { it.videoFx in COLOR_FX }
    if (fx.isEmpty()) return base
    val m = if (base == null) ColorMatrix() else ColorMatrix(base)
    for (l in fx) {
        val target = when (l.videoFx) {
            VideoFx.INVERT -> floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f)
            VideoFx.DUOTONE -> floatArrayOf(0.35f, 0.6f, 0.1f, 0f, 30f, 0.1f, 0.3f, 0.1f, 0f, 0f, 0.3f, 0.5f, 0.3f, 0f, 60f, 0f, 0f, 0f, 1f, 0f)
            VideoFx.MONO -> ColorMatrix().apply { setSaturation(0f) }.array
            VideoFx.VHS -> floatArrayOf(1.1f, 0.05f, 0f, 0f, 8f, 0f, 0.95f, 0f, 0f, 6f, 0f, 0.05f, 1.05f, 0f, 16f, 0f, 0f, 0f, 1f, 0f)
            else -> hue(((t - l.startMs) / 1000f * 120f) % 360f)
        }
        m.postConcat(ColorMatrix(mix(target, l.amount)))
    }
    return m.array.copyOf()
}

private val COLOR_FX = setOf(VideoFx.INVERT, VideoFx.DUOTONE, VideoFx.MONO, VideoFx.VHS, VideoFx.RAINBOW)

/** Mezcla una matriz con la identidad. */
fun mix(target: FloatArray, amount: Float): FloatArray {
    val id = ColorMatrix().array
    return FloatArray(20) { id[it] + (target[it] - id[it]) * amount }
}

private fun hue(deg: Float): FloatArray {
    val c = kotlin.math.cos(deg * PI.toFloat() / 180)
    val s = sin(deg * PI.toFloat() / 180)
    val r = 0.213f
    val g = 0.715f
    val b = 0.072f
    return floatArrayOf(
        r + c * (1 - r) - s * r, g - c * g - s * g, b - c * b + s * (1 - b), 0f, 0f,
        r - c * r + s * 0.143f, g + c * (1 - g) + s * 0.140f, b - c * b - s * 0.283f, 0f, 0f,
        r - c * r - s * (1 - r), g - c * g + s * g, b + c * (1 - b) + s * b, 0f, 0f,
        0f, 0f, 0f, 1f, 0f)
}

/** Lo que el efecto dibuja encima del video. [local] son los ms desde que empieza. */
fun drawFx(canvas: Canvas, w: Float, h: Float, local: Long, l: Layer) {
    val a = l.amount.coerceIn(0f, 1f)
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    val frame = local / 33
    val random = Random(frame)
    fun alpha(v: Float) = (v.coerceIn(0f, 1f) * 255).toInt()
    fun scanlines(strength: Float) {
        p.color = Color.argb(alpha(strength), 0, 0, 0)
        var y = 0f
        while (y < h) { canvas.drawRect(0f, y, w, y + h / 320, p); y += h / 160 }
    }
    fun grain(count: Int, strength: Float) {
        repeat(count) {
            val v = if (random.nextBoolean()) 255 else 0
            p.color = Color.argb(alpha(strength), v, v, v)
            val x = random.nextFloat() * w
            val y = random.nextFloat() * h
            canvas.drawRect(x, y, x + w / 240, y + w / 240, p)
        }
    }
    when (l.videoFx) {
        // Dos destellos por segundo como máximo, para no molestar la vista.
        VideoFx.FLASH -> {
            val f = 1 - (local % 500) / 180f
            if (f > 0) { p.color = Color.argb(alpha(f * a), 255, 255, 255); canvas.drawRect(0f, 0f, w, h, p) }
        }
        VideoFx.SPARK -> repeat(14) {
            val r = Random(it * 97L + local / 400)
            val grow = sin((local % 400) / 400f * PI.toFloat())
            val x = r.nextFloat() * w
            val y = r.nextFloat() * h
            val size = w * 0.05f * a * grow
            p.color = Color.argb(alpha(grow), 255, 250, 210)
            p.strokeWidth = w * 0.006f
            canvas.drawLine(x - size, y, x + size, y, p)
            canvas.drawLine(x, y - size, x, y + size, p)
        }
        VideoFx.LEAK -> {
            val x = w * (0.5f + 0.6f * sin(local / 900f))
            p.shader = RadialGradient(x, h * 0.2f, w * 0.9f, Color.argb(alpha(0.7f * a), 255, 140, 60),
                Color.TRANSPARENT, Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, w, h, p)
        }
        VideoFx.VIGNETTE -> {
            p.shader = RadialGradient(w / 2, h / 2, maxOf(w, h) * 0.65f,
                intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(alpha(a), 0, 0, 0)),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, w, h, p)
        }
        VideoFx.GLITCH -> repeat((3 + 8 * a).toInt()) {
            val y = random.nextFloat() * h
            val color = if (random.nextBoolean()) Color.CYAN else Color.MAGENTA
            p.color = Color.argb(alpha(0.45f * a), Color.red(color), Color.green(color), Color.blue(color))
            val x = random.nextFloat() * w * 0.5f
            canvas.drawRect(x, y, x + random.nextFloat() * w * 0.8f, y + random.nextFloat() * h * 0.02f, p)
        }
        VideoFx.VHS -> {
            scanlines(0.22f * a)
            grain(150, 0.3f * a)
            val y = (local % 2500) / 2500f * h
            p.color = Color.argb(alpha(0.18f * a), 255, 255, 255)
            canvas.drawRect(0f, y, w, y + h * 0.03f, p)
        }
        VideoFx.GRAIN -> grain((300 + 900 * a).toInt(), 0.45f * a)
        VideoFx.SCAN -> scanlines(0.55f * a)
        VideoFx.CINEMA -> {
            p.color = Color.BLACK
            val bar = h * 0.14f * a
            canvas.drawRect(0f, 0f, w, bar, p)
            canvas.drawRect(0f, h - bar, w, h, p)
        }
        else -> Unit
    }
}

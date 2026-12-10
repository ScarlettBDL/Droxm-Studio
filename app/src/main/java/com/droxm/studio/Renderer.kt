package com.droxm.studio

import android.content.Context
import android.graphics.*
import android.net.Uri
import android.util.LruCache
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

private const val ANIM_MS = 500L
private const val TRANSITION_MS = 400L

/** Un solo dibujante para la vista previa y la exportación: lo que ves es lo que sale. */
class Renderer(private val context: Context) {
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val paint = Paint()
    private val path = Path()

    fun bitmap(uri: String, max: Int = 1280): Bitmap? = cache.get("$uri@$max") ?: runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, Uri.parse(uri))) { d, info, _ ->
            val big = maxOf(info.size.width, info.size.height)
            if (big > max) d.setTargetSize(
                (info.size.width * max / big).coerceAtLeast(1), (info.size.height * max / big).coerceAtLeast(1))
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }.also { cache.put("$uri@$max", it) }
    }.getOrNull()

    @Synchronized
    fun draw(canvas: Canvas, w: Float, h: Float, t: Long, project: Project) {
        drawTransition(canvas, w, h, t, project)
        for (l in project.layers) if (l.visibleAt(t)) drawLayer(canvas, w, h, t - l.startMs, l)
    }

    /** Capa visible más arriba bajo el punto, para elegirla tocando la vista previa. */
    fun hit(px: Float, py: Float, w: Float, h: Float, t: Long, layers: List<Layer>): Layer? =
        layers.lastOrNull { l ->
            if (!l.visibleAt(t)) return@lastOrNull false
            val local = t - l.startMs
            val s = l.scale.at(local)
            val halfW = w * s * if (l.kind == Kind.TEXT) 0.06f * l.text.lines().maxOf { it.length }.coerceAtLeast(2)
                else if (l.kind == Kind.IMAGE) 0.25f else 0.18f
            val halfH = w * s * if (l.kind == Kind.TEXT) 0.07f * l.text.lines().size
                else if (l.kind == Kind.IMAGE) 0.25f else 0.18f
            abs(px - l.x.at(local) * w) <= halfW && abs(py - l.y.at(local) * h) <= halfH
        }

    /** Fundido o destello centrado en el corte donde empieza cada clip. */
    private fun drawTransition(canvas: Canvas, w: Float, h: Float, t: Long, project: Project) {
        var cut = 0L
        for (c in project.clips) {
            val dist = abs(t - cut)
            cut += c.durMs
            if (c.transition == Transition.NONE || dist >= TRANSITION_MS) continue
            paint.reset()
            paint.color = if (c.transition == Transition.FADE) Color.BLACK else Color.WHITE
            paint.alpha = (255 * (1 - dist / TRANSITION_MS.toFloat())).toInt()
            canvas.drawRect(0f, 0f, w, h, paint)
        }
    }

    private fun drawLayer(canvas: Canvas, w: Float, h: Float, local: Long, l: Layer) {
        var x = l.x.at(local)
        var y = l.y.at(local)
        var s = l.scale.at(local)
        var turn = l.rotation.at(local)
        var alpha = l.alpha.at(local)
        var typed = 1f

        val span = minOf(ANIM_MS, l.durMs / 2).coerceAtLeast(1)
        fun animate(anim: Anim, progress: Float) {
            if (progress >= 1f) return
            val p = Ease.OUT.apply(progress.coerceIn(0f, 1f))
            when (anim) {
                Anim.NONE -> Unit
                Anim.FADE -> alpha *= p
                Anim.ZOOM -> { s *= p.coerceAtLeast(0.01f); alpha *= p }
                Anim.UP -> { y += (1 - p) * 0.2f; alpha *= p }
                Anim.SIDE -> { x -= (1 - p) * 0.4f; alpha *= p }
                Anim.SPIN -> { turn -= (1 - p) * 180; s *= p.coerceAtLeast(0.01f) }
                Anim.TYPE -> if (l.kind == Kind.TEXT) typed = progress.coerceIn(0f, 1f) else alpha *= p
            }
        }
        animate(l.animIn, local / span.toFloat())
        animate(l.animOut, (l.durMs - local) / span.toFloat())

        paint.reset()
        paint.flags = Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG
        paint.color = l.color
        paint.alpha = (alpha.coerceIn(0f, 1f) * 255).toInt()

        canvas.save()
        canvas.translate(x * w, y * h)
        canvas.rotate(turn)
        when (l.kind) {
            Kind.TEXT -> drawText(canvas, w * 0.09f * s, l, typed)
            Kind.IMAGE -> drawImage(canvas, w * 0.25f * s, l)
            Kind.AUDIO -> Unit
            else -> {
                val r = w * 0.18f * s
                shape(l.kind, r)
                style(l, r * 0.3f)
                canvas.drawPath(path, paint)
                if (l.fx == Fx.OUTLINE) outline(r * 0.08f) { canvas.drawPath(path, paint) }
            }
        }
        canvas.restore()
    }

    private fun style(l: Layer, size: Float) {
        when (l.fx) {
            Fx.SHADOW -> paint.setShadowLayer(size * 0.5f, size * 0.15f, size * 0.25f, 0xB0000000.toInt())
            Fx.GLOW -> paint.setShadowLayer(size, 0f, 0f, l.color)
            else -> Unit
        }
    }

    private fun contrastOf(color: Int) =
        if (Color.luminance(color) > 0.4f) Color.BLACK else Color.WHITE

    private inline fun outline(width: Float, draw: () -> Unit) {
        val alpha = paint.alpha
        paint.clearShadowLayer()
        paint.style = Paint.Style.STROKE
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = width
        paint.color = contrastOf(paint.color)
        paint.alpha = alpha
        draw()
        paint.style = Paint.Style.FILL
    }

    private fun drawText(canvas: Canvas, size: Float, l: Layer, typed: Float) {
        paint.textSize = size
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = Typeface.create(l.font.family, Typeface.BOLD)
        val lines = l.text.split('\n')
        val lh = paint.fontSpacing
        val first = -(lines.size - 1) * lh / 2 - (paint.ascent() + paint.descent()) / 2

        if (l.fx == Fx.BOX) {
            val half = lines.maxOf { paint.measureText(it) } / 2 + size * 0.35f
            val tall = lines.size * lh / 2 + size * 0.15f
            val alpha = paint.alpha
            paint.color = contrastOf(l.color)
            paint.alpha = alpha * 3 / 4
            canvas.drawRoundRect(-half, -tall, half, tall, size * 0.25f, size * 0.25f, paint)
            paint.color = l.color
            paint.alpha = alpha
        }

        var left = (l.text.length * typed).toInt()
        val shown = lines.map { line -> line.take(left.coerceAtLeast(0)).also { left -= line.length + 1 } }
        fun lines() = shown.forEachIndexed { i, line -> canvas.drawText(line, 0f, first + i * lh, paint) }

        style(l, size * 0.35f)
        if (l.fx == Fx.OUTLINE) {
            val color = paint.color
            outline(size * 0.14f) { lines() }
            paint.color = color
        }
        lines()
    }

    private fun drawImage(canvas: Canvas, hw: Float, l: Layer) {
        val b = bitmap(l.uri) ?: return
        val hh = hw * b.height / b.width
        val r = minOf(hw, hh)
        val box = if (l.mask == Mask.CIRCLE || l.mask == Mask.DIAMOND) RectF(-r, -r, r, r) else RectF(-hw, -hh, hw, hh)
        path.reset()
        when (l.mask) {
            Mask.NONE -> path.addRect(box, Path.Direction.CW)
            Mask.CIRCLE -> path.addCircle(0f, 0f, r, Path.Direction.CW)
            Mask.ROUNDED -> path.addRoundRect(box, r * 0.25f, r * 0.25f, Path.Direction.CW)
            Mask.DIAMOND -> { path.moveTo(0f, -r); path.lineTo(r, 0f); path.lineTo(0f, r); path.lineTo(-r, 0f); path.close() }
        }
        if (l.fx == Fx.SHADOW || l.fx == Fx.GLOW) {
            // La sombra se dibuja con la forma de la máscara, debajo de la imagen.
            val alpha = paint.alpha
            paint.color = if (l.fx == Fx.GLOW) l.color else Color.BLACK
            paint.alpha = alpha
            style(l, r * 0.2f)
            canvas.drawPath(path, paint)
            paint.clearShadowLayer()
        }
        canvas.save()
        canvas.clipPath(path)
        canvas.drawBitmap(b, null, RectF(-hw, -hh, hw, hh), paint)
        canvas.restore()
        if (l.fx == Fx.OUTLINE) {
            val alpha = paint.alpha
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = r * 0.06f
            paint.color = l.color
            paint.alpha = alpha
            canvas.drawPath(path, paint)
        }
    }

    private fun shape(kind: Kind, r: Float) {
        path.reset()
        when (kind) {
            Kind.CIRCLE -> path.addCircle(0f, 0f, r, Path.Direction.CW)
            Kind.TRIANGLE -> polygon(3) { r }
            Kind.STAR -> polygon(10) { if (it % 2 == 0) r else r * 0.45f }
            else -> path.addRoundRect(-r, -r, r, r, r * 0.12f, r * 0.12f, Path.Direction.CW)
        }
    }

    private fun polygon(points: Int, radius: (Int) -> Float) {
        for (i in 0 until points) {
            val a = -Math.PI / 2 + i * 2 * Math.PI / points
            val px = (cos(a) * radius(i)).toFloat()
            val py = (sin(a) * radius(i)).toFloat()
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close()
    }
}

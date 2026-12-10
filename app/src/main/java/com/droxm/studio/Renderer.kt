package com.droxm.studio

import android.content.Context
import android.graphics.*
import android.net.Uri
import android.util.LruCache

/** Un solo dibujante para la vista previa y la exportación: lo que ves es lo que sale. */
class Renderer(private val context: Context) {
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    fun bitmap(uri: String, max: Int = 1280): Bitmap? = cache.get("$uri@$max") ?: runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, Uri.parse(uri))) { d, info, _ ->
            val big = maxOf(info.size.width, info.size.height)
            if (big > max) d.setTargetSize(
                (info.size.width * max / big).coerceAtLeast(1), (info.size.height * max / big).coerceAtLeast(1))
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }.also { cache.put("$uri@$max", it) }
    }.getOrNull()

    @Synchronized
    fun draw(canvas: Canvas, w: Float, h: Float, t: Long, layers: List<Layer>) {
        for (l in layers) {
            if (!l.visibleAt(t)) continue
            val local = t - l.startMs
            val s = l.scale.at(local)
            canvas.save()
            canvas.translate(l.x.at(local) * w, l.y.at(local) * h)
            canvas.rotate(l.rotation.at(local))
            paint.reset()
            paint.flags = Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG
            paint.color = l.color
            paint.alpha = (l.alpha.at(local).coerceIn(0f, 1f) * 255).toInt()
            when (l.kind) {
                Kind.TEXT -> {
                    paint.textSize = w * 0.09f * s
                    paint.textAlign = Paint.Align.CENTER
                    paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    paint.setShadowLayer(paint.textSize * 0.08f, 0f, paint.textSize * 0.04f, 0x99000000.toInt())
                    val lines = l.text.split('\n')
                    val lh = paint.fontSpacing
                    val first = -(lines.size - 1) * lh / 2 - (paint.ascent() + paint.descent()) / 2
                    lines.forEachIndexed { i, line -> canvas.drawText(line, 0f, first + i * lh, paint) }
                }
                Kind.RECT -> {
                    val half = w * 0.18f * s
                    canvas.drawRoundRect(-half, -half, half, half, half * 0.12f, half * 0.12f, paint)
                }
                Kind.CIRCLE -> canvas.drawCircle(0f, 0f, w * 0.18f * s, paint)
                Kind.IMAGE -> bitmap(l.uri)?.let { b ->
                    val hw = w * 0.25f * s
                    val hh = hw * b.height / b.width
                    canvas.drawBitmap(b, null, RectF(-hw, -hh, hw, hh), paint)
                }
                Kind.AUDIO -> Unit
            }
            canvas.restore()
        }
    }
}

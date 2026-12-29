package com.droxm.studio

import android.content.Context
import android.graphics.*
import android.net.Uri
import android.util.LruCache
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

private const val ANIM_MS = 500L
internal const val TRANSITION_MS = 400L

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

    private val faces = HashMap<String, Typeface>()

    private fun face(l: Layer): Typeface {
        if (l.fontUri.isNotEmpty()) {
            faces[l.fontUri]?.let { return it }
            runCatching { Typeface.createFromFile(l.fontUri) }.getOrNull()?.let { faces[l.fontUri] = it; return it }
        }
        return Typeface.create(l.font.family, Typeface.BOLD)
    }

    @Synchronized
    fun draw(canvas: Canvas, w: Float, h: Float, t: Long, project: Project) {
        drawTransition(canvas, w, h, t, project)
        // Los efectos van pegados al video, debajo de textos y figuras.
        for (l in project.layers) if (l.kind == Kind.FX && l.visibleAt(t)) drawFx(canvas, w, h, t - l.startMs, l)
        val camera = project.cameraAt(t)
        for (l in project.layers) {
            if (l.kind == Kind.FX || l.kind == Kind.CAMERA || !l.visibleAt(t)) continue
            canvas.save()
            if (camera != null && l.followsCamera) canvas.concat(camera.matrix(l.z, w, h))
            drawLayer(canvas, w, h, t - l.startMs, l)
            canvas.restore()
        }
    }

    /** Capa visible más arriba bajo el punto, para elegirla tocando la vista previa. */
    @Synchronized
    fun hit(px: Float, py: Float, w: Float, h: Float, t: Long, project: Project): Layer? =
        project.layers.lastOrNull { l ->
            if (!l.visibleAt(t)) return@lastOrNull false
            val local = t - l.startMs
            val box = bounds(l, local, w, h)
            if (box.isEmpty) return@lastOrNull false
            // Se lleva el toque a las coordenadas de la capa (sin giro ni posición).
            val angle = Math.toRadians(-l.rotation.at(local).toDouble())
            // Y se deshace lo que movió la cámara.
            val point = floatArrayOf(px, py)
            val camera = project.cameraAt(t)
            if (camera != null && l.followsCamera) {
                val back = Matrix()
                if (camera.matrix(l.z, w, h).invert(back)) back.mapPoints(point)
            }
            val dx = point[0] - l.x.at(local) * w
            val dy = point[1] - l.y.at(local) * h
            box.inset(-w * 0.02f, -w * 0.02f)
            box.contains((dx * cos(angle) - dy * sin(angle)).toFloat(), (dx * sin(angle) + dy * cos(angle)).toFloat())
        }

    @Synchronized
    fun textWidth(l: Layer, line: String, size: Float): Float {
        paint.reset()
        paint.textSize = size
        paint.typeface = face(l)
        return paint.measureText(line)
    }

    /** Caja de la capa tal como queda en la pantalla en el instante [t] (con giro y cámara). */
    @Synchronized
    fun screenBox(l: Layer, t: Long, project: Project, w: Float, h: Float): RectF {
        val local = t - l.startMs
        val box = RectF(bounds(l, local, w, h))
        if (box.isEmpty) return box
        Matrix().apply { setRotate(l.rotation.at(local)); postTranslate(l.x.at(local) * w, l.y.at(local) * h) }.mapRect(box)
        if (l.followsCamera) project.cameraAt(t)?.matrix(l.z, w, h)?.mapRect(box)
        return box
    }

    /** Caja de la capa en píxeles, relativa a su centro y sin giro. */
    private fun bounds(l: Layer, local: Long, w: Float, h: Float): RectF {
        val s = l.scale.at(local)
        fun box(hw: Float, hh: Float) = RectF(-hw, -hh, hw, hh)
        return when (l.kind) {
            Kind.TEXT -> {
                paint.reset()
                paint.textSize = w * 0.09f * s
                paint.typeface = face(l)
                val lines = l.text.split('\n')
                box(lines.maxOf { paint.measureText(it) } / 2, lines.size * paint.fontSpacing * l.spacing / 2)
            }
            Kind.IMAGE, Kind.VIDEO -> box(w * 0.25f * s, w * 0.25f * s)
            Kind.SUBS -> box(w * 0.45f * s, w * 0.1f * s)
            Kind.PATH -> if (l.points.isEmpty()) RectF() else RectF(
                l.points.minOf { it.x } * w * s, l.points.minOf { it.y } * w * s,
                l.points.maxOf { it.x } * w * s, l.points.maxOf { it.y } * w * s)
            Kind.GROUP -> RectF().also { all ->
                for (c in l.children) {
                    val at = (local - c.startMs).coerceIn(0, c.durMs)
                    val b = bounds(c, at, w, h)
                    b.offset((c.x.at(at) - 0.5f) * w, (c.y.at(at) - 0.5f) * h)
                    all.union(RectF(b.left * s, b.top * s, b.right * s, b.bottom * s))
                }
            }
            Kind.AUDIO, Kind.FX, Kind.CAMERA -> RectF()
            Kind.PHONE -> box(w * 0.18f * s * l.wide, w * 0.37f * s * l.tall)
            else -> box(w * 0.18f * s * l.wide, w * 0.18f * s * l.tall)
        }
    }

    /** Fundido o destello centrado en el corte donde empieza cada clip. */
    private fun drawTransition(canvas: Canvas, w: Float, h: Float, t: Long, project: Project) {
        var cut = 0L
        for (c in project.clips) {
            val dist = abs(t - cut)
            cut += c.durMs
            if (c.transition == Transition.NONE || dist >= TRANSITION_MS) continue
            paint.reset()
            val cover = 1 - dist / TRANSITION_MS.toFloat()
            paint.color = Color.BLACK
            if (c.transition == Transition.IRIS) {
                path.reset()
                path.fillType = Path.FillType.EVEN_ODD
                path.addRect(0f, 0f, w, h, Path.Direction.CW)
                path.addCircle(w / 2, h / 2, kotlin.math.hypot(w, h) / 2 * (1 - cover), Path.Direction.CW)
                canvas.drawPath(path, paint)
                path.fillType = Path.FillType.WINDING
                continue
            }
            if (c.transition == Transition.BLINDS) {
                for (i in 0 until 8) canvas.drawRect(0f, h * i / 8, w, h * i / 8 + h / 8 * cover, paint)
                continue
            }
            if (c.transition == Transition.BARS) {
                for (i in 0 until 6) {
                    val top = if (i % 2 == 0) 0f else h * (1 - cover)
                    canvas.drawRect(w * i / 6, top, w * (i + 1) / 6 + 1, top + h * cover, paint)
                }
                continue
            }
            if (c.transition == Transition.WIPE) {
                // Una cortina negra avanza hasta el corte y sigue de largo.
                if (t < cut - c.durMs) canvas.drawRect(0f, 0f, w * cover, h, paint)
                else canvas.drawRect(w * (1 - cover), 0f, w, h, paint)
                continue
            }
            paint.color = if (c.transition == Transition.FADE) Color.BLACK else Color.WHITE
            paint.alpha = (255 * (1 - dist / TRANSITION_MS.toFloat())).toInt()
            canvas.drawRect(0f, 0f, w, h, paint)
        }
    }

    private fun drawLayer(canvas: Canvas, w: Float, h: Float, local: Long, l: Layer, opacity: Float = 1f) {
        var x = l.x.at(local)
        var y = l.y.at(local)
        var s = l.scale.at(local)
        var turn = l.rotation.at(local)
        var alpha = l.alpha.at(local) * opacity
        var typed = 1f
        var flipX = 0f
        var flipY = 0f

        val span = minOf(ANIM_MS, l.durMs / 2).coerceAtLeast(1)
        fun animate(anim: Anim, progress: Float, entry: Boolean) {
            if (progress >= 1f) return
            val p = Ease.OUT.apply(progress.coerceIn(0f, 1f))
            when (anim) {
                Anim.NONE -> Unit
                Anim.FADE -> alpha *= p
                Anim.ZOOM -> { s *= p.coerceAtLeast(0.01f); alpha *= p }
                Anim.UP -> { y += (1 - p) * 0.2f; alpha *= p }
                Anim.FALL -> { y += (1 - p) * (if (entry) -0.2f else 0.2f); alpha *= p }
                Anim.SIDE -> { x -= (1 - p) * 0.4f; alpha *= p }
                Anim.SPIN -> { turn -= (1 - p) * 180; s *= p.coerceAtLeast(0.01f) }
                Anim.FLIP -> { flipY += (1 - p) * (if (entry) -100f else 100f); alpha *= (progress * 3).coerceIn(0f, 1f) }
                Anim.ROLL -> { flipX += (1 - p) * (if (entry) -100f else 100f); alpha *= (progress * 3).coerceIn(0f, 1f) }
                Anim.POP -> { s *= (progress + sin(progress * Math.PI.toFloat()) * 0.3f).coerceAtLeast(0.01f); alpha *= p }
                Anim.BOUNCE -> {
                    y += (1 - Ease.BOUNCE.apply(progress)) * (if (entry) -0.25f else 0.25f)
                    alpha *= (progress * 4).coerceIn(0f, 1f)
                }
                Anim.SHAKE -> { x += sin(progress * 40f) * 0.03f * (1 - progress); alpha *= p }
                Anim.TYPE -> if (l.kind == Kind.TEXT) typed = progress.coerceIn(0f, 1f) else alpha *= p
            }
        }
        animate(l.animIn, local / span.toFloat(), true)
        animate(l.animOut, (l.durMs - local) / span.toFloat(), false)

        val base = l.tiltAt(local)
        val tilt = base.copy(x = base.x + flipX, y = base.y + flipY)

        fun content() {
        paint.reset()
        paint.flags = Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG
        paint.color = l.color
        paint.alpha = (alpha.coerceIn(0f, 1f) * 255).toInt()
        // Las copias del volumen se pintan de un solo color.
        paint.colorFilter = shade

        when (l.kind) {
            Kind.TEXT -> drawText(canvas, w * 0.09f * s, l, typed)
            Kind.IMAGE, Kind.VIDEO -> drawImage(canvas, w * 0.25f * s, l, local)
            Kind.AUDIO, Kind.FX, Kind.CAMERA -> Unit
            Kind.PATH -> drawPath(canvas, w, s, l)
            Kind.SUBS -> drawWords(canvas, w, w * 0.105f * s, local + l.trimMs, l, alpha.coerceIn(0f, 1f))
            Kind.GROUP -> {
                canvas.scale(s, s)
                canvas.translate(-w / 2, -h / 2)
                for (c in l.children) {
                    val at = local - c.startMs
                    if (c.kind != Kind.AUDIO && at >= 0 && at < c.durMs) drawLayer(canvas, w, h, at, c, alpha.coerceIn(0f, 1f))
                }
            }
            Kind.PHONE -> drawPhone(canvas, w * 0.18f * s * l.wide, w * 0.37f * s * l.tall, l)
            else -> {
                val r = w * 0.18f * s
                shape(l, r)
                style(l, r * 0.3f)
                canvas.drawPath(path, paint)
                if (l.fx == Fx.OUTLINE) outline(r * 0.08f) { canvas.drawPath(path, paint) }
            }
        }
        }

        canvas.save()
        canvas.translate(x * w, (y + tilt.lift) * h)
        val thick = l.depth.coerceIn(0f, 1f) * w * 0.12f * s.coerceAtMost(3f)
        if (thick <= 0f && tilt.flat) {
            canvas.rotate(turn)
            content()
        } else {
            // Volumen: copias del mismo contenido, cada vez más atrás, dibujadas de la más lejana a la más cercana.
            val steps = if (thick <= 0f) 0 else (thick / 2f).toInt().coerceIn(1, 24)
            val dark = PorterDuffColorFilter(
                if (l.depthColor != 0) l.depthColor else darker(l.color), PorterDuff.Mode.SRC_IN)
            val outer = shade
            for (i in 0..steps) {
                // De frente, la cara es la copia 0; de espaldas, la más profunda pasa adelante.
                val k = if (tilt.facing) steps - i else i
                val face = i == steps
                val z = if (steps == 0) 0f else thick * k / steps
                shade = if (face) outer else outer ?: dark
                canvas.save()
                // Un corrimiento fijo deja ver el canto aunque la capa esté de frente.
                canvas.translate(z * 0.45f, z * 0.45f)
                canvas.concat(tiltMatrix(tilt, w, z))
                canvas.rotate(turn)
                content()
                canvas.restore()
            }
            shade = outer
        }
        canvas.restore()
    }

    private var shade: ColorFilter? = null

    private fun darker(color: Int) = Color.rgb(
        (Color.red(color) * 0.45f).toInt(), (Color.green(color) * 0.45f).toInt(), (Color.blue(color) * 0.45f).toInt())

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
        paint.typeface = face(l)
        val lines = l.text.split('\n')
        val lh = paint.fontSpacing * l.spacing
        val widest = lines.maxOf { paint.measureText(it) }
        paint.textAlign = when (l.align) {
            Align.LEFT -> Paint.Align.LEFT
            Align.CENTER -> Paint.Align.CENTER
            Align.RIGHT -> Paint.Align.RIGHT
        }
        val anchor = when (l.align) { Align.LEFT -> -widest / 2; Align.CENTER -> 0f; Align.RIGHT -> widest / 2 }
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
        fun lines() = shown.forEachIndexed { i, line -> canvas.drawText(line, anchor, first + i * lh, paint) }

        style(l, size * 0.35f)
        if (l.fx == Fx.OUTLINE) {
            val color = paint.color
            outline(size * 0.14f) { lines() }
            paint.color = color
        }
        lines()
    }

    /** La imagen de la capa en ese momento, ya recortada por croma si corresponde. */
    private fun picture(l: Layer, local: Long): Bitmap? {
        val uri = if (l.kind != Kind.VIDEO) l.uri else {
            val last = (l.srcMs * PIP_FPS / 1000 - 1).coerceAtLeast(0)
            val i = ((local + l.trimMs) * PIP_FPS / 1000).coerceIn(0, last)
            Uri.fromFile(java.io.File(l.uri, "$i.jpg")).toString()
        }
        val source = bitmap(uri, if (l.chroma == 0) 1280 else 720) ?: return null
        if (l.chroma == 0) return source
        val key = "$uri#${l.chroma}"
        return cache.get(key) ?: chromaKey(source, l.chroma).also { cache.put(key, it) }
    }

    private fun drawImage(canvas: Canvas, hw: Float, l: Layer, local: Long) {
        val b = picture(l, local) ?: return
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

    private fun drawPath(canvas: Canvas, w: Float, s: Float, l: Layer) {
        if (l.points.size < 2) return
        buildPath(path, l.points, l.closed, w * s)
        style(l, w * 0.04f)
        val alpha = paint.alpha
        if (l.filled) {
            canvas.drawPath(path, paint)
            paint.clearShadowLayer()
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = l.stroke * w * s
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        if (!l.filled) canvas.drawPath(path, paint)
        if (l.fx == Fx.OUTLINE) {
            outline(l.stroke * w * s * 1.8f) { canvas.drawPath(path, paint) }
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = l.stroke * w * s
            paint.color = l.color
            paint.alpha = alpha
            canvas.drawPath(path, paint)
        }
    }

    /** Agrupa las palabras en renglones: por cantidad o cuando hay una pausa larga. */
    private fun chunks(l: Layer): List<List<Word>> {
        chunkCache?.let { if (it.first === l.words && it.second == l.perLine) return it.third }
        val out = mutableListOf<MutableList<Word>>()
        for (word in l.words) {
            val last = out.lastOrNull()
            if (last == null || last.size >= l.perLine.coerceAtLeast(1) || word.startMs - last.last().endMs > 700) {
                out.add(mutableListOf(word))
            } else last.add(word)
        }
        chunkCache = Triple(l.words, l.perLine, out)
        return out
    }

    private var chunkCache: Triple<List<Word>, Int, List<List<Word>>>? = null

    private fun drawWords(canvas: Canvas, w: Float, base: Float, t: Long, l: Layer, opacity: Float) {
        val single = l.template == Template.SINGLE
        val all = chunks(if (single) l.copy(perLine = 1) else l)
        val index = all.indexOfLast { it.first().startMs <= t }
        if (index < 0) return
        val words = all[index]
        val next = all.getOrNull(index + 1)?.first()?.startMs ?: Long.MAX_VALUE
        val end = minOf(words.last().endMs + 500, next)
        if (t >= end) return

        var size = if (single) base * 1.6f else base
        paint.typeface = face(l)
        paint.textAlign = Paint.Align.LEFT
        paint.textSize = size
        var widths = words.map { paint.measureText(it.text) }
        val total = widths.sum() + paint.measureText(" ") * (words.size - 1)
        if (total > w * 0.92f) {
            size *= w * 0.92f / total
            paint.textSize = size
            widths = words.map { paint.measureText(it.text) }
        }
        val space = paint.measureText(" ")
        var x = -(widths.sum() + space * (words.size - 1)) / 2
        val baseline = -(paint.ascent() + paint.descent()) / 2
        // El renglón entero se desvanece justo antes de cambiar.
        val leaving = ((end - t) / 200f).coerceIn(0f, 1f)

        words.forEachIndexed { i, word ->
            val until = words.getOrNull(i + 1)?.startMs ?: word.endMs
            val current = t >= word.startMs && t < until
            val said = t >= word.startMs
            var color = l.color
            var alpha = opacity
            var dy = 0f
            var zoom = 1f
            val enter = Ease.OUT.apply(((t - word.startMs) / 220f).coerceIn(0f, 1f))
            when (l.template) {
                Template.HIGHLIGHT -> if (current) { color = l.highlight; zoom = 1.08f }
                Template.BOX -> Unit
                Template.JUMP -> {
                    val fall = ((t - until) / 350f).coerceIn(0f, 1f)
                    alpha *= if (said) enter * (1 - fall) else 0f
                    dy = (1 - enter) * size + fall * fall * size * 1.5f
                    if (current) color = l.highlight
                }
                Template.RISE -> {
                    alpha *= if (said) enter * leaving else 0f
                    dy = (1 - enter) * size + (1 - leaving) * size
                    if (current) color = l.highlight
                }
                Template.KARAOKE -> if (said && !current) color = l.highlight
                Template.SINGLE -> {
                    zoom = 0.6f + 0.4f * enter
                    alpha *= enter * leaving
                    color = if (index % 2 == 0) l.color else l.highlight
                }
                Template.APPEAR -> alpha *= if (said) enter else 0f
                Template.NEON -> if (current) color = l.highlight
            }
            val width = widths[i]
            if (alpha > 0.01f) {
                canvas.save()
                canvas.translate(x + width / 2, dy)
                canvas.scale(zoom, zoom)
                val a = (alpha * 255).toInt()
                paint.style = Paint.Style.FILL
                if (l.template == Template.BOX && current) {
                    paint.color = l.highlight
                    paint.alpha = a
                    canvas.drawRoundRect(-width / 2 - size * 0.18f, -size * 0.62f, width / 2 + size * 0.18f, size * 0.62f,
                        size * 0.2f, size * 0.2f, paint)
                }
                // Contorno oscuro para que se lea sobre cualquier fondo.
                paint.style = Paint.Style.STROKE
                paint.strokeJoin = Paint.Join.ROUND
                paint.strokeWidth = size * 0.14f
                paint.color = Color.BLACK
                paint.alpha = a
                canvas.drawText(word.text, -width / 2, baseline, paint)
                paint.style = Paint.Style.FILL
                // En la caja la letra va en el color base, o negra si se confundiría con ella.
                paint.color = if (l.template == Template.KARAOKE && current) l.color
                    else if (l.template == Template.BOX && current && contrastOf(l.highlight) == contrastOf(color)) contrastOf(l.highlight)
                    else color
                paint.alpha = a
                if (l.template == Template.NEON && current) paint.setShadowLayer(size * 0.45f, 0f, 0f, l.highlight)
                canvas.drawText(word.text, -width / 2, baseline, paint)
                paint.clearShadowLayer()
                if (l.template == Template.KARAOKE && current) {
                    // Relleno de izquierda a derecha mientras se dice.
                    val p = ((t - word.startMs).toFloat() / (word.endMs - word.startMs).coerceAtLeast(1)).coerceIn(0f, 1f)
                    canvas.clipRect(-width / 2, -size, -width / 2 + width * p, size)
                    paint.color = l.highlight
                    paint.alpha = a
                    canvas.drawText(word.text, -width / 2, baseline, paint)
                }
                canvas.restore()
            }
            x += width + space
        }
    }

    /** Marco de celular: con imagen la muestra en la pantalla; sin ella queda hueco y se ve el video. */
    private fun drawPhone(canvas: Canvas, hx: Float, hy: Float, l: Layer) {
        val bezel = hx * 0.09f
        val round = hx * (if (l.corner >= 0) l.corner * 0.6f else 0.28f)
        val screen = RectF(-hx + bezel, -hy + bezel, hx - bezel, hy - bezel)
        val color = paint.color
        val alpha = paint.alpha
        if (l.uri.isNotEmpty()) bitmap(l.uri)?.let { b ->
            val k = maxOf(screen.width() / b.width, screen.height() / b.height)
            path.reset()
            path.addRoundRect(screen, round, round, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(path)
            canvas.drawBitmap(b, null, RectF(-b.width * k / 2, -b.height * k / 2, b.width * k / 2, b.height * k / 2), paint)
            canvas.restore()
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = bezel
        paint.color = color
        paint.alpha = alpha
        style(l, bezel * 4)
        canvas.drawRoundRect(-hx + bezel / 2, -hy + bezel / 2, hx - bezel / 2, hy - bezel / 2, round + bezel / 2, round + bezel / 2, paint)
        paint.clearShadowLayer()
        paint.style = Paint.Style.FILL
        canvas.drawRoundRect(-hx * 0.3f, screen.top + bezel * 0.6f, hx * 0.3f, screen.top + bezel * 2.2f, bezel, bezel, paint)
    }

    private fun shape(l: Layer, r: Float) {
        path.reset()
        if (l.kind == Kind.RECT) {
            val hx = r * l.wide
            val hy = r * l.tall
            val round = if (l.corner >= 0) l.corner * minOf(hx, hy) else r * 0.12f
            path.addRoundRect(-hx, -hy, hx, hy, round, round, Path.Direction.CW)
            return
        }
        when (l.kind) {
            Kind.CIRCLE -> path.addCircle(0f, 0f, r, Path.Direction.CW)
            Kind.TRIANGLE -> polygon(3) { r }
            Kind.HEART -> {
                path.moveTo(0f, r * 0.9f)
                path.cubicTo(-r * 1.4f, r * 0.1f, -r * 0.8f, -r * 0.95f, 0f, -r * 0.35f)
                path.cubicTo(r * 0.8f, -r * 0.95f, r * 1.4f, r * 0.1f, 0f, r * 0.9f)
                path.close()
            }
            Kind.ARROW -> {
                path.moveTo(-r, -r * 0.3f); path.lineTo(r * 0.2f, -r * 0.3f); path.lineTo(r * 0.2f, -r * 0.7f)
                path.lineTo(r, 0f); path.lineTo(r * 0.2f, r * 0.7f); path.lineTo(r * 0.2f, r * 0.3f)
                path.lineTo(-r, r * 0.3f); path.close()
            }
            Kind.STAR -> polygon(10) { if (it % 2 == 0) r else r * 0.45f }
            else -> path.addRoundRect(-r, -r, r, r, r * 0.12f, r * 0.12f, Path.Direction.CW)
        }
        if (l.wide != 1f || l.tall != 1f) path.transform(Matrix().apply { setScale(l.wide, l.tall) })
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

/** Une los puntos: curva suave por los marcados como tales y recta en los demás. */
fun buildPath(path: Path, points: List<Pt>, closed: Boolean, unit: Float) {
    path.reset()
    if (points.isEmpty()) return
    val n = points.size
    fun at(i: Int) = if (closed) points[(i + n) % n] else points[i.coerceIn(0, n - 1)]
    path.moveTo(points[0].x * unit, points[0].y * unit)
    for (i in 0 until if (closed) n else n - 1) {
        val a = at(i)
        val b = at(i + 1)
        val before = at(i - 1)
        val after = at(i + 2)
        val c1x = if (a.smooth) a.x + (b.x - before.x) / 6 else a.x
        val c1y = if (a.smooth) a.y + (b.y - before.y) / 6 else a.y
        val c2x = if (b.smooth) b.x - (after.x - a.x) / 6 else b.x
        val c2y = if (b.smooth) b.y - (after.y - a.y) / 6 else b.y
        path.cubicTo(c1x * unit, c1y * unit, c2x * unit, c2y * unit, b.x * unit, b.y * unit)
    }
    if (closed) path.close()
}

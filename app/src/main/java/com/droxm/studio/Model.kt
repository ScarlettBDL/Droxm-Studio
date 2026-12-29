package com.droxm.studio

import android.graphics.ColorMatrix
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

/** Curva del tramo que sale de un keyframe. */
enum class Ease(val label: String) {
    LINEAR("Lineal"), IN("Acelera"), OUT("Frena"), IN_OUT("Suave"),
    BOUNCE("Rebote"), ELASTIC("Elástico"), HOLD("Salto"), CUSTOM("Propia");

    fun apply(p: Float): Float = when (this) {
        LINEAR -> p
        IN -> p * p * p
        OUT -> 1 - (1 - p).pow(3)
        IN_OUT -> p * p * (3 - 2 * p)
        BOUNCE -> {
            val n = 7.5625f
            val d = 2.75f
            when {
                p < 1 / d -> n * p * p
                p < 2 / d -> (p - 1.5f / d).let { n * it * it + 0.75f }
                p < 2.5f / d -> (p - 2.25f / d).let { n * it * it + 0.9375f }
                else -> (p - 2.625f / d).let { n * it * it + 0.984375f }
            }
        }
        ELASTIC -> if (p <= 0f || p >= 1f) p.coerceIn(0f, 1f)
            else 2f.pow(-10 * p) * sin((p * 10 - 0.75f) * (2 * PI.toFloat() / 3)) + 1
        HOLD -> if (p < 1f) 0f else 1f
        CUSTOM -> p
    }
}

/** Tolerancia para considerar que el cursor está sobre un keyframe. */
const val KEY_SNAP_MS = 60L

/** Curva propia: los dos puntos de control de una Bézier cúbica de (0,0) a (1,1). */
data class Bezier(val x1: Float = 0.4f, val y1: Float = 0f, val x2: Float = 0.2f, val y2: Float = 1f) {
    private fun at(s: Float, a: Float, b: Float) = 3 * (1 - s) * (1 - s) * s * a + 3 * (1 - s) * s * s * b + s * s * s

    fun apply(p: Float): Float {
        if (p <= 0f) return 0f
        if (p >= 1f) return 1f
        var low = 0f
        var high = 1f
        repeat(18) {
            val mid = (low + high) / 2
            if (at(mid, x1, x2) < p) low = mid else high = mid
        }
        return at((low + high) / 2, y1, y2)
    }
}

/** Keyframe en tiempo local de la capa (ms desde su inicio). */
data class Key(val t: Long, val v: Float, val ease: Ease = Ease.LINEAR, val bezier: Bezier = Bezier()) {
    fun progress(p: Float) = if (ease == Ease.CUSTOM) bezier.apply(p) else ease.apply(p)
}

/** Propiedad animable. Sin keyframes vale [base]. */
data class Prop(val base: Float, val keys: List<Key> = emptyList()) {
    fun at(t: Long): Float {
        if (keys.isEmpty()) return base
        if (t <= keys.first().t) return keys.first().v
        for (i in 1 until keys.size) {
            val b = keys[i]
            if (t <= b.t) {
                val a = keys[i - 1]
                val p = (t - a.t).toFloat() / (b.t - a.t).coerceAtLeast(1)
                return a.v + (b.v - a.v) * a.progress(p)
            }
        }
        return keys.last().v
    }

    fun keyAt(t: Long) = keys.find { abs(it.t - t) <= KEY_SNAP_MS }

    /** Cambia el valor: si está animada crea o actualiza el keyframe en [t]. */
    fun with(t: Long, v: Float) = if (keys.isEmpty()) copy(base = v) else addKey(t, v)

    fun addKey(t: Long, v: Float = at(t)): Prop {
        val old = keyAt(t)
        val key = old?.copy(v = v) ?: Key(t, v)
        return copy(keys = (keys.filterNot { it === old } + key).sortedBy { it.t })
    }

    fun removeKey(t: Long): Prop {
        val old = keyAt(t) ?: return this
        val rest = keys.filterNot { it === old }
        return Prop(if (rest.isEmpty()) old.v else base, rest)
    }

    /** Keyframe del que sale el tramo donde cae [t]; pasado el último, el último tramo. */
    fun segment(t: Long): Key? =
        if (keys.isEmpty()) null
        else keys[keys.indexOfLast { it.t <= t + KEY_SNAP_MS }.coerceIn(0, maxOf(keys.size - 2, 0))]

    /** Aplica la curva al tramo que contiene [t]. */
    fun ease(t: Long, e: Ease, bezier: Bezier? = null): Prop {
        val target = segment(t) ?: return this
        return copy(keys = keys.map { if (it === target) it.copy(ease = e, bezier = bezier ?: it.bezier) else it })
    }

    fun shift(by: Long) = copy(keys = keys.map { it.copy(t = it.t - by) })
}

enum class Filter(val label: String) { NONE("Normal"), BW("B/N"), SEPIA("Sepia"), WARM("Cálido"), COLD("Frío"), VIVID("Vívido"), INVERT("Negativo"),
    CINE("Cine"), FADE("Desvaído"), DRAMA("Dramático"), NIGHT("Noche") }
enum class Transition(val label: String) { NONE("Corte"), FADE("Fundido"), FLASH("Destello"), WIPE("Barrido"), IRIS("Círculo"), BLINDS("Persianas"), BARS("Barras"),
    ZOOM("Zoom"), SLIDE("Deslizar"), WHIP("Barrido rápido");

    /** Las que mueven el video en lugar de taparlo. */
    val moves get() = this == ZOOM || this == SLIDE || this == WHIP
}
enum class Motion(val label: String) {
    NONE("Quieto"), ZOOM_IN("Acercar"), ZOOM_OUT("Alejar"), PAN_LEFT("A la izq."), PAN_RIGHT("A la der.");

    /** Escala y desplazamiento horizontal (en mitades de ancho) a mitad de camino [p] del clip. */
    fun at(p: Float): Pair<Float, Float> = when (this) {
        NONE -> 1f to 0f
        ZOOM_IN -> (1f + 0.25f * p) to 0f
        ZOOM_OUT -> (1.25f - 0.25f * p) to 0f
        PAN_LEFT -> 1.3f to (0.28f - 0.56f * p)
        PAN_RIGHT -> 1.3f to (-0.28f + 0.56f * p)
    }
}
enum class Anim(val label: String) { NONE("Nada"), POP("Pop"), BOUNCE("Rebote"), SHAKE("Temblar"), FADE("Fundido"), ZOOM("Zoom"), UP("Subir"), FALL("Caer"), SIDE("Deslizar"), SPIN("Girar"), TYPE("Máquina"), FLIP("Voltear 3D"), ROLL("Rodar 3D") }
enum class Font(val label: String, val family: String) { SANS("Normal", "sans-serif"), SERIF("Serif", "serif"), MONO("Mono", "monospace"), HAND("Manuscrita", "cursive"), COND("Angosta", "sans-serif-condensed") }
enum class Fx(val label: String) { NONE("Ninguno"), SHADOW("Sombra"), GLOW("Brillo"), OUTLINE("Borde"), BOX("Fondo") }
/** Plantillas de subtítulos. */
enum class Template(val label: String) {
    HIGHLIGHT("Resaltado"), BOX("Caja"), JUMP("Sube y cae"), RISE("Arriba"), KARAOKE("Karaoke"),
    SINGLE("Una palabra"), APPEAR("Aparece"), NEON("Neón")
}

/** Una palabra de subtítulo; tiempos relativos al inicio original de la capa. */
data class Word(val text: String, val startMs: Long, val endMs: Long)

/** Punto de un dibujo, en anchos de pantalla y relativo al centro de la capa. */
data class Pt(val x: Float, val y: Float, val smooth: Boolean = true)

enum class Mask(val label: String) { NONE("Sin máscara"), CIRCLE("Círculo"), ROUNDED("Redondeada"), DIAMOND("Rombo") }

data class Clip(
    val id: Long, val uri: String, val isImage: Boolean,
    val srcMs: Long, val trimMs: Long, val durMs: Long,
    val width: Int, val height: Int,
    val speed: Float = 1f, val volume: Float = 1f,
    val filter: Filter = Filter.NONE,
    val bright: Float = 0f, val contrast: Float = 1f, val saturation: Float = 1f,
    val transition: Transition = Transition.NONE,
    val motion: Motion = Motion.NONE,
    /** Cuartos de vuelta a la derecha (0..3) y espejo horizontal. */
    val turn: Int = 0, val mirror: Boolean = false,
    val filterAmount: Float = 1f, val exposure: Float = 0f, val temp: Float = 0f, val tint: Float = 0f,
    /** Encuadre: acercamiento, corrimiento (fracción de la pantalla) y giro libre en grados. */
    val zoom: Float = 1f, val panX: Float = 0f, val panY: Float = 0f, val angle: Float = 0f,
    /** Inclinación 3D del video, en grados. */
    val tiltX: Float = 0f, val tiltY: Float = 0f,
    /** Cuánto dura la transición a cada lado del corte. */
    val transMs: Long = 400,
) {
    /** Milisegundos del archivo original para un punto a [at] ms del inicio del clip. */
    fun sourceMs(at: Long) = trimMs + (at * speed).toLong()

    /** Matriz de color 4x5 del filtro y los ajustes, o null si no cambia nada. */
    fun colorMatrix(): FloatArray? {
        if (filter == Filter.NONE && bright == 0f && contrast == 1f && saturation == 1f &&
            exposure == 0f && temp == 0f && tint == 0f) return null
        val m = ColorMatrix()
        when (filter) {
            Filter.NONE -> Unit
            Filter.BW -> m.setSaturation(0f)
            Filter.SEPIA -> m.set(floatArrayOf(
                0.393f, 0.769f, 0.189f, 0f, 0f, 0.349f, 0.686f, 0.168f, 0f, 0f,
                0.272f, 0.534f, 0.131f, 0f, 0f, 0f, 0f, 0f, 1f, 0f))
            Filter.WARM -> m.setScale(1.12f, 1.02f, 0.86f, 1f)
            Filter.COLD -> m.setScale(0.88f, 1f, 1.14f, 1f)
            Filter.VIVID -> m.setSaturation(1.5f)
            Filter.CINE -> m.setScale(1.1f, 1.0f, 0.88f, 1f)
            Filter.FADE -> m.set(floatArrayOf(
                0.8f, 0f, 0f, 0f, 38f, 0f, 0.8f, 0f, 0f, 38f, 0f, 0f, 0.8f, 0f, 42f, 0f, 0f, 0f, 1f, 0f))
            Filter.DRAMA -> m.set(floatArrayOf(
                1.35f, -0.1f, -0.1f, 0f, -45f, -0.1f, 1.35f, -0.1f, 0f, -45f, -0.1f, -0.1f, 1.35f, 0f, -45f, 0f, 0f, 0f, 1f, 0f))
            Filter.NIGHT -> m.setScale(0.65f, 0.8f, 1.2f, 1f)
            Filter.INVERT -> m.set(floatArrayOf(
                -1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f))
        }
        if (filter != Filter.NONE && filterAmount < 1f) m.set(mix(m.array.copyOf(), filterAmount))
        if (exposure != 0f || temp != 0f || tint != 0f) m.postConcat(ColorMatrix().apply {
            val e = 1 + exposure * 0.6f
            setScale(e * (1 + temp * 0.2f), e * (1 + tint * 0.2f), e * (1 - temp * 0.2f), 1f)
        })
        m.postConcat(ColorMatrix().apply { setSaturation(saturation) })
        val o = 128f * (1 - contrast) + bright * 100f
        m.postConcat(ColorMatrix(floatArrayOf(
            contrast, 0f, 0f, 0f, o, 0f, contrast, 0f, 0f, o, 0f, 0f, contrast, 0f, o, 0f, 0f, 0f, 1f, 0f)))
        return m.array.copyOf()
    }
}

enum class Kind { TEXT, IMAGE, RECT, CIRCLE, TRIANGLE, STAR, AUDIO, PATH, GROUP, SUBS, HEART, ARROW, FX, VIDEO, PHONE, CAMERA, BACKDROP }
enum class TextAnim(val label: String) { NONE("Entero"), WORDS("Por palabra"), LETTERS("Por letra"), WAVE("Onda") }
enum class Align(val label: String) { CENTER("Centro"), LEFT("Izquierda"), RIGHT("Derecha") }

data class Layer(
    val id: Long, val kind: Kind,
    val startMs: Long, val durMs: Long,
    val text: String = "", val uri: String = "",
    val color: Int = -1,
    val x: Prop = Prop(0.5f), val y: Prop = Prop(0.5f),
    val scale: Prop = Prop(1f), val rotation: Prop = Prop(0f), val alpha: Prop = Prop(1f),
    val trimMs: Long = 0, val srcMs: Long = 0, val volume: Float = 1f,
    val font: Font = Font.SANS, val fx: Fx = Fx.NONE, val mask: Mask = Mask.NONE,
    val animIn: Anim = Anim.NONE, val animOut: Anim = Anim.NONE,
    val points: List<Pt> = emptyList(), val stroke: Float = 0.012f, val filled: Boolean = false, val closed: Boolean = false,
    val words: List<Word> = emptyList(), val template: Template = Template.HIGHLIGHT,
    val highlight: Int = 0xFFFACC15.toInt(), val perLine: Int = 3,
    /** Capas unidas; sus tiempos son relativos al grupo. */
    val children: List<Layer> = emptyList(),
    /** Fundido del volumen al empezar y al terminar (audio). */
    val fadeInMs: Long = 0, val fadeOutMs: Long = 0,
    /** Oculta la capa en la vista previa y la exportación (en audio, la silencia). */
    val hidden: Boolean = false,
    /** Bloqueada: no se mueve, recorta ni borra hasta desbloquearla. */
    val locked: Boolean = false,
    /** Solo en capas de efecto. */
    val videoFx: VideoFx = VideoFx.SHAKE, val amount: Float = 0.7f,
    /** Color que se vuelve transparente en imágenes y videos superpuestos; 0 = ninguno. */
    val chroma: Int = 0,
    /** Golpes del ritmo, en ms del archivo de audio. */
    val beats: List<Long> = emptyList(),
    /** Figuras: multiplicadores de ancho y alto, y redondeo de esquinas (0..1; -1 = el normal). */
    val wide: Float = 1f, val tall: Float = 1f, val corner: Float = -1f,
    /** Texto: alineación, interlineado y fuente importada (ruta del archivo). */
    val align: Align = Align.CENTER, val spacing: Float = 1f, val fontUri: String = "",
    /** 3D: inclinación (animable), volumen (0..1) y su color (0 = el de la capa oscurecido). */
    val tiltX: Prop = Prop(0f), val tiltY: Prop = Prop(0f),
    val depth: Float = 0f, val depthColor: Int = 0,
    /** Animación 3D continua, cuánto se mueve y a qué velocidad (también la de los efectos 3D de video). */
    val spin: Spin = Spin.NONE, val spinAmount: Float = 0.6f, val rate: Float = 1f,
    /** Distancia a la cámara (0 = a la altura del video) y si queda fija a la pantalla. */
    val z: Float = 0f, val pinned: Boolean = false,
    /** Efectos apilados, mezcla con lo de abajo y capa que le hace de máscara (0 = ninguna). */
    val effects: List<Effect> = emptyList(), val blend: Blend = Blend.NORMAL, val matte: Long = 0,
    /** Texto animado por partes y espacio entre letras (en emes). */
    val textAnim: TextAnim = TextAnim.NONE, val tracking: Float = 0f,
    /** Volumen animable (audio), además del volumen fijo. */
    val gain: Prop = Prop(1f),
) {
    /** Multiplicador de volumen [local] ms después del inicio de la capa. */
    fun fadeGain(local: Long): Float {
        var g = 1f
        if (fadeInMs > 0 && local < fadeInMs) g = minOf(g, local.coerceAtLeast(0) / fadeInMs.toFloat())
        if (fadeOutMs > 0 && durMs - local < fadeOutMs) g = minOf(g, (durMs - local).coerceAtLeast(0) / fadeOutMs.toFloat())
        return g
    }

    val endMs get() = startMs + durMs
    fun visibleAt(t: Long) = !hidden && kind != Kind.AUDIO && t >= startMs && t < endMs

    private val props get() = listOf(x, y, scale, rotation, alpha, tiltX, tiltY) +
        effects.flatMap { it.params.values } + if (kind == Kind.AUDIO) listOf(gain) else emptyList()
    val keyTimes get() = props.flatMap { p -> p.keys.map { it.t } }.distinct().sorted()
    fun hasKey(t: Long) = props.any { it.keyAt(t) != null }
    fun segmentAt(t: Long) = props.firstNotNullOfOrNull { it.segment(t) }
    fun easeAt(t: Long) = segmentAt(t)?.ease

    fun mapProps(f: (Prop) -> Prop) =
        copy(x = f(x), y = f(y), scale = f(scale), rotation = f(rotation), alpha = f(alpha), tiltX = f(tiltX), tiltY = f(tiltY),
            effects = effects.map { e -> e.copy(params = e.params.mapValues { f(it.value) }) }, gain = f(gain))
}

enum class Ratio(val label: String, val w: Int, val h: Int) {
    VERTICAL("9:16", 720, 1280), WIDE("16:9", 1280, 720), SQUARE("1:1", 720, 720), PORTRAIT("4:5", 720, 900)
}

data class Project(
    val clips: List<Clip> = emptyList(),
    val layers: List<Layer> = emptyList(),
    val ratio: Ratio = Ratio.VERTICAL,
) {
    val durationMs get() = clips.sumOf { it.durMs }

    fun clipStart(index: Int) = clips.take(index).sumOf { it.durMs }

    fun clipIndexAt(t: Long): Int {
        var acc = 0L
        clips.forEachIndexed { i, c -> acc += c.durMs; if (t < acc) return i }
        return clips.lastIndex
    }

    fun toJson(): String = JSONObject()
        .put("ratio", ratio.name)
        .put("clips", JSONArray(clips.map { c ->
            JSONObject().put("id", c.id).put("uri", c.uri).put("img", c.isImage)
                .put("src", c.srcMs).put("trim", c.trimMs).put("dur", c.durMs)
                .put("w", c.width).put("h", c.height)
                .put("speed", c.speed.toDouble()).put("vol", c.volume.toDouble()).put("filter", c.filter.name)
                .put("bright", c.bright.toDouble()).put("contrast", c.contrast.toDouble())
                .put("sat", c.saturation.toDouble()).put("trans", c.transition.name)
                .put("motion", c.motion.name).put("turn", c.turn).put("mirror", c.mirror)
                .put("famount", c.filterAmount.toDouble()).put("expo", c.exposure.toDouble())
                .put("temp", c.temp.toDouble()).put("tint", c.tint.toDouble())
                .put("zoom", c.zoom.toDouble()).put("panx", c.panX.toDouble())
                .put("pany", c.panY.toDouble()).put("angle", c.angle.toDouble())
                .put("tiltx", c.tiltX.toDouble()).put("tilty", c.tiltY.toDouble()).put("transms", c.transMs)
        }))
        .put("layers", JSONArray(layers.map { it.json() }))
        .toString()

    companion object {
        fun fromJson(s: String): Project {
            val o = JSONObject(s)
            // Los campos nuevos tienen valor por defecto para abrir proyectos de la versión anterior.
            return Project(
                clips = o.getJSONArray("clips").objects().map {
                    Clip(it.getLong("id"), it.getString("uri"), it.getBoolean("img"), it.getLong("src"),
                        it.getLong("trim"), it.getLong("dur"), it.getInt("w"), it.getInt("h"),
                        it.optDouble("speed", 1.0).toFloat(), it.optDouble("vol", 1.0).toFloat(),
                        it.enum("filter", Filter.NONE), it.optDouble("bright", 0.0).toFloat(),
                        it.optDouble("contrast", 1.0).toFloat(), it.optDouble("sat", 1.0).toFloat(),
                        it.enum("trans", Transition.NONE), it.enum("motion", Motion.NONE),
                        it.optInt("turn", 0), it.optBoolean("mirror"),
                        it.optDouble("famount", 1.0).toFloat(), it.optDouble("expo", 0.0).toFloat(),
                        it.optDouble("temp", 0.0).toFloat(), it.optDouble("tint", 0.0).toFloat(),
                        it.optDouble("zoom", 1.0).toFloat(), it.optDouble("panx", 0.0).toFloat(),
                        it.optDouble("pany", 0.0).toFloat(), it.optDouble("angle", 0.0).toFloat(),
                        it.optDouble("tiltx", 0.0).toFloat(), it.optDouble("tilty", 0.0).toFloat(), it.optLong("transms", 400))
                },
                layers = o.getJSONArray("layers").objects().map { layer(it) },
                ratio = Ratio.valueOf(o.getString("ratio")),
            )
        }

        private fun Layer.json(): JSONObject = JSONObject()
            .put("id", id).put("kind", kind.name).put("start", startMs).put("dur", durMs)
            .put("text", text).put("uri", uri).put("color", color)
            .put("x", x.toJson()).put("y", y.toJson()).put("s", scale.toJson())
            .put("r", rotation.toJson()).put("a", alpha.toJson())
            .put("trim", trimMs).put("src", srcMs).put("vol", volume.toDouble())
            .put("font", font.name).put("fx", fx.name).put("mask", mask.name)
            .put("in", animIn.name).put("out", animOut.name)
            .put("stroke", stroke.toDouble()).put("filled", filled).put("closed", closed)
            .put("template", template.name).put("highlight", highlight).put("perLine", perLine)
            .put("points", JSONArray(points.map { JSONArray().put(it.x.toDouble()).put(it.y.toDouble()).put(it.smooth) }))
            .put("words", JSONArray(words.map { JSONArray().put(it.text).put(it.startMs).put(it.endMs) }))
            .put("children", JSONArray(children.map { it.json() }))
            .put("hidden", hidden).put("fadeIn", fadeInMs).put("fadeOut", fadeOutMs)
            .put("locked", locked).put("vfx", videoFx.name).put("amount", amount.toDouble())
            .put("chroma", chroma).put("beats", JSONArray(beats))
            .put("wide", wide.toDouble()).put("tall", tall.toDouble()).put("corner", corner.toDouble())
            .put("align", align.name).put("spacing", spacing.toDouble()).put("fontUri", fontUri)
            .put("tx", tiltX.toJson()).put("ty", tiltY.toJson()).put("depth", depth.toDouble()).put("depthColor", depthColor)
            .put("spin", spin.name).put("spinAmount", spinAmount.toDouble()).put("rate", rate.toDouble())
            .put("z", z.toDouble()).put("pinned", pinned)
            .put("effects", JSONArray(effects.map { it.json() })).put("blend", blend.name).put("matte", matte)
            .put("textAnim", textAnim.name).put("tracking", tracking.toDouble()).put("gain", gain.toJson())

        private fun JSONObject.arrays(key: String) =
            optJSONArray(key)?.let { a -> (0 until a.length()).map { a.getJSONArray(it) } }.orEmpty()

        private fun layer(o: JSONObject): Layer = Layer(
            o.getLong("id"), Kind.valueOf(o.getString("kind")), o.getLong("start"), o.getLong("dur"),
            o.getString("text"), o.getString("uri"), o.getInt("color"),
            propFrom(o.getJSONObject("x")), propFrom(o.getJSONObject("y")), propFrom(o.getJSONObject("s")),
            propFrom(o.getJSONObject("r")), propFrom(o.getJSONObject("a")),
            o.getLong("trim"), o.getLong("src"), o.getDouble("vol").toFloat(),
            o.enum("font", Font.SANS), o.enum("fx", Fx.NONE), o.enum("mask", Mask.NONE),
            o.enum("in", Anim.NONE), o.enum("out", Anim.NONE),
            o.arrays("points").map { Pt(it.getDouble(0).toFloat(), it.getDouble(1).toFloat(), it.getBoolean(2)) },
            o.optDouble("stroke", 0.012).toFloat(), o.optBoolean("filled"), o.optBoolean("closed"),
            o.arrays("words").map { Word(it.getString(0), it.getLong(1), it.getLong(2)) },
            o.enum("template", Template.HIGHLIGHT), o.optInt("highlight", 0xFFFACC15.toInt()), o.optInt("perLine", 3),
            o.optJSONArray("children")?.objects().orEmpty().map { layer(it) },
            hidden = o.optBoolean("hidden"), fadeInMs = o.optLong("fadeIn"), fadeOutMs = o.optLong("fadeOut"),
            locked = o.optBoolean("locked"), videoFx = o.enum("vfx", VideoFx.SHAKE),
            amount = o.optDouble("amount", 0.7).toFloat(),
            chroma = o.optInt("chroma"),
            wide = o.optDouble("wide", 1.0).toFloat(), tall = o.optDouble("tall", 1.0).toFloat(),
            corner = o.optDouble("corner", -1.0).toFloat(), align = o.enum("align", Align.CENTER),
            spacing = o.optDouble("spacing", 1.0).toFloat(), fontUri = o.optString("fontUri"),
            tiltX = o.optJSONObject("tx")?.let { propFrom(it) } ?: Prop(0f), tiltY = o.optJSONObject("ty")?.let { propFrom(it) } ?: Prop(0f),
            depth = o.optDouble("depth", 0.0).toFloat(), depthColor = o.optInt("depthColor"),
            spin = o.enum("spin", Spin.NONE), spinAmount = o.optDouble("spinAmount", 0.6).toFloat(),
            rate = o.optDouble("rate", 1.0).toFloat(), z = o.optDouble("z", 0.0).toFloat(), pinned = o.optBoolean("pinned"),
            effects = o.optJSONArray("effects")?.let { a -> (0 until a.length()).mapNotNull { effectFrom(a.getJSONObject(it)) } }.orEmpty(),
            blend = o.enum("blend", Blend.NORMAL), matte = o.optLong("matte"), textAnim = o.enum("textAnim", TextAnim.NONE),
            tracking = o.optDouble("tracking", 0.0).toFloat(), gain = o.optJSONObject("gain")?.let { propFrom(it) } ?: Prop(1f),
            beats = o.optJSONArray("beats")?.let { a -> (0 until a.length()).map { a.getLong(it) } }.orEmpty(),
        )

        private inline fun <reified T : Enum<T>> JSONObject.enum(key: String, default: T): T =
            enumValues<T>().find { it.name == optString(key) } ?: default

        private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }


    }
}

fun Prop.toJson() = JSONObject().put("b", base.toDouble())
    .put("k", JSONArray(keys.map {
        JSONArray().put(it.t).put(it.v.toDouble()).put(it.ease.name)
            .put(it.bezier.x1.toDouble()).put(it.bezier.y1.toDouble())
            .put(it.bezier.x2.toDouble()).put(it.bezier.y2.toDouble())
    }))

fun propFrom(o: JSONObject): Prop {
    val k = o.getJSONArray("k")
    return Prop(o.getDouble("b").toFloat(), (0 until k.length()).map {
        val p = k.getJSONArray(it)
        val d = Bezier()
        Key(p.getLong(0), p.getDouble(1).toFloat(),
            Ease.entries.find { e -> e.name == p.optString(2) } ?: Ease.LINEAR,
            Bezier(p.optDouble(3, d.x1.toDouble()).toFloat(), p.optDouble(4, d.y1.toDouble()).toFloat(),
                p.optDouble(5, d.x2.toDouble()).toFloat(), p.optDouble(6, d.y2.toDouble()).toFloat()))
    })
}

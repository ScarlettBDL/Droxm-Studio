package com.droxm.studio

import android.graphics.BlendMode
import org.json.JSONObject

/** Un parámetro de efecto: se puede animar con keyframes. */
class Param(val key: String, val label: String, val min: Float, val max: Float, val def: Float)

private fun p(key: String, label: String, min: Float, max: Float, def: Float) = Param(key, label, min, max, def)

private val SPEED = p("speed", "Velocidad", 0f, 4f, 1f)

/**
 * Efectos que se apilan sobre una capa. [shader] los distingue: los de imagen corren en la tarjeta gráfica,
 * los demás mueven o repiten la capa. Los del grupo "Fondo" generan la imagen desde cero.
 */
enum class FxType(
    val label: String, val group: String, val params: List<Param>,
    val color: Int? = null, val color2: Int? = null, val shader: Boolean = false,
) {
    MOTION_BLUR("Desenfoque de mov.", "Desenfoque", listOf(p("amount", "Obturador", 0f, 1f, 0.5f), p("samples", "Muestras", 3f, 16f, 8f))),
    BLUR("Gaussiano", "Desenfoque", listOf(p("radius", "Radio", 0f, 60f, 12f)), shader = true),
    BLUR_DIR("Direccional", "Desenfoque", listOf(p("radius", "Largo", 0f, 80f, 24f), p("angle", "Ángulo", -180f, 180f, 0f)), shader = true),
    BLUR_ZOOM("De zoom", "Desenfoque", listOf(p("amount", "Fuerza", 0f, 1f, 0.4f)), shader = true),

    GLOW("Brillo", "Luz y color", listOf(p("intensity", "Intensidad", 0f, 3f, 1.2f), p("radius", "Radio", 2f, 60f, 18f),
        p("tint", "Teñir", 0f, 1f, 0.8f)), color = 0xFF8B5CF6.toInt(), shader = true),
    RGB("Separación RGB", "Luz y color", listOf(p("amount", "Separación", 0f, 40f, 8f), p("angle", "Ángulo", -180f, 180f, 0f),
        p("shake", "Vibración", 0f, 1f, 0f)), shader = true),
    TINT("Teñir", "Luz y color", listOf(p("amount", "Cuánto", 0f, 1f, 1f)), color = 0xFF22D3EE.toInt(), shader = true),
    GRADIENT("Degradado", "Luz y color", listOf(p("amount", "Cuánto", 0f, 1f, 1f), p("angle", "Ángulo", -180f, 180f, 90f)),
        color = 0xFF8B5CF6.toInt(), color2 = 0xFF22D3EE.toInt(), shader = true),
    STROKE("Borde", "Luz y color", listOf(p("width", "Grosor", 1f, 24f, 6f)), color = 0xFF000000.toInt(), shader = true),
    LONG_SHADOW("Sombra larga", "Luz y color", listOf(p("length", "Largo", 0f, 160f, 60f), p("angle", "Ángulo", -180f, 180f, 45f),
        p("opacity", "Opacidad", 0f, 1f, 0.6f)), color = 0xFF000000.toInt(), shader = true),

    TILE("Motion Tile", "Distorsión", listOf(p("mirror", "Espejar", 0f, 1f, 1f), p("size", "Tamaño", 0.2f, 2f, 1f),
        p("x", "Correr ↔", -2f, 2f, 0f), p("y", "Correr ↕", -2f, 2f, 0f)), shader = true),
    WAVES("Ondas", "Distorsión", listOf(p("amplitude", "Altura", 0f, 60f, 14f), p("length", "Largo de onda", 20f, 400f, 120f), SPEED), shader = true),
    TURBULENCE("Turbulencia", "Distorsión", listOf(p("amount", "Fuerza", 0f, 60f, 18f), p("size", "Tamaño", 10f, 300f, 70f), SPEED), shader = true),
    BULGE("Abultar / pellizcar", "Distorsión", listOf(p("amount", "Fuerza", -1f, 1f, 0.5f), p("radius", "Radio", 0.2f, 2f, 1f)), shader = true),
    SWIRL("Remolino", "Distorsión", listOf(p("angle", "Giro", -720f, 720f, 180f), p("radius", "Radio", 0.2f, 2f, 1f)), shader = true),
    MIRROR("Espejo", "Distorsión", listOf(p("angle", "Ángulo", -180f, 180f, 0f)), shader = true),
    KALEIDO("Caleidoscopio", "Distorsión", listOf(p("segments", "Porciones", 2f, 16f, 6f), p("angle", "Ángulo", -180f, 180f, 0f), SPEED), shader = true),

    OSCILLATE("Oscilar", "Movimiento", listOf(p("mode", "Pos/Esc/Áng", 0f, 2f, 0f), p("strength", "Fuerza", 0f, 1f, 0.4f), SPEED,
        p("angle", "Dirección", -180f, 180f, 90f))),
    WIGGLE("Sacudida al azar", "Movimiento", listOf(p("strength", "Posición", 0f, 1f, 0.3f), p("turn", "Giro", 0f, 1f, 0.2f), SPEED)),
    STRETCH("Estirar", "Movimiento", listOf(p("x", "Ancho", 0.1f, 4f, 1f), p("y", "Alto", 0.1f, 4f, 1f))),
    SQUEEZE("Exprimir (habla)", "Movimiento", listOf(p("amount", "Intensidad", 0f, 1f, 0.5f), p("speed", "Velocidad", 0.5f, 10f, 4f),
        p("smooth", "Suavidad", 0f, 1f, 0.5f), p("volume", "Compensar ancho", 0f, 1f, 1f))),
    ECHO("Eco / estela", "Movimiento", listOf(p("count", "Copias", 1f, 12f, 5f), p("delay", "Atraso (s)", 0.02f, 0.5f, 0.08f),
        p("fade", "Se apaga", 0f, 1f, 0.6f))),
    REPEATER("Repetidor", "Movimiento", listOf(p("mode", "Línea/Grilla/Círc.", 0f, 2f, 0f), p("count", "Copias", 2f, 25f, 5f),
        p("x", "Separación ↔", -1f, 1f, 0.2f), p("y", "Separación ↕", -1f, 1f, 0.1f), p("delay", "Desfase (s)", 0f, 0.5f, 0f))),
    POSTERIZE("Posterizar tiempo", "Movimiento", listOf(p("fps", "Cuadros/s", 2f, 24f, 8f))),

    WIPE("Barrido", "Revelar", listOf(p("progress", "Avance", 0f, 1f, 0.5f), p("angle", "Ángulo", -180f, 180f, 0f),
        p("soft", "Borde suave", 0f, 0.5f, 0.05f)), shader = true),
    DRAW("Trazo progresivo", "Revelar", listOf(p("progress", "Avance", 0f, 1f, 1f))),

    MESH("Degradado de malla", "Fondo", listOf(SPEED, p("size", "Tamaño", 0.3f, 3f, 1f)),
        color = 0xFF4C1D95.toInt(), color2 = 0xFF0E7490.toInt(), shader = true),
    RADIAL("Degradado radial", "Fondo", listOf(p("size", "Tamaño", 0.2f, 2f, 1f), p("x", "Centro ↔", 0f, 1f, 0.5f), p("y", "Centro ↕", 0f, 1f, 0.5f)),
        color = 0xFF6D28D9.toInt(), color2 = 0xFF0B0B12.toInt(), shader = true),
    NOISE("Ruido orgánico", "Fondo", listOf(SPEED, p("size", "Tamaño", 0.3f, 3f, 1f)),
        color = 0xFF111827.toInt(), color2 = 0xFF7C3AED.toInt(), shader = true),
    BLOBS("Manchas fluidas", "Fondo", listOf(SPEED, p("size", "Tamaño", 0.3f, 3f, 1f), p("backdrop", "Fondo", 0f, 1f, 1f)),
        color = 0xFFEC4899.toInt(), color2 = 0xFF1E1B4B.toInt(), shader = true),
    FLOOR("Grilla en perspectiva", "Fondo", listOf(SPEED, p("size", "Separación", 0.3f, 3f, 1f), p("width", "Grosor", 0.5f, 6f, 2f),
        p("backdrop", "Fondo", 0f, 1f, 1f)), color = 0xFF22D3EE.toInt(), color2 = 0xFF0B0B18.toInt(), shader = true),
    PARTICLES("Partículas", "Fondo", listOf(SPEED, p("size", "Tamaño", 0.3f, 4f, 1f), p("density", "Cantidad", 0.1f, 1f, 0.5f),
        p("backdrop", "Fondo", 0f, 1f, 0f)), color = 0xFFFFFFFF.toInt(), color2 = 0xFF0B0B18.toInt(), shader = true),
    RAYS("Rayos de luz", "Fondo", listOf(SPEED, p("size", "Cantidad", 3f, 30f, 10f), p("intensity", "Intensidad", 0f, 1f, 0.6f),
        p("backdrop", "Fondo", 0f, 1f, 1f)), color = 0xFFFDE68A.toInt(), color2 = 0xFF1E1B4B.toInt(), shader = true),
    STRIPES("Rayas", "Fondo", listOf(p("size", "Separación", 10f, 300f, 80f), p("width", "Grosor", 0.05f, 0.95f, 0.5f),
        p("angle", "Ángulo", -180f, 180f, 45f), SPEED, p("backdrop", "Fondo", 0f, 1f, 0f)),
        color = 0xFFFFFFFF.toInt(), color2 = 0xFF111827.toInt(), shader = true),
    GRID("Cuadrícula", "Fondo", listOf(p("size", "Separación", 10f, 300f, 90f), p("width", "Grosor", 0.5f, 12f, 2f),
        p("angle", "Ángulo", -90f, 90f, 0f), SPEED, p("backdrop", "Fondo", 0f, 1f, 0f)),
        color = 0xFF8B5CF6.toInt(), color2 = 0xFF0B0B12.toInt(), shader = true),
    GRAIN_BG("Grano suave", "Fondo", listOf(p("amount", "Cuánto", 0f, 1f, 0.2f), p("size", "Tamaño", 1f, 6f, 2f)), shader = true),
    VIGNETTE_BG("Viñeta", "Fondo", listOf(p("amount", "Cuánto", 0f, 1f, 0.7f), p("size", "Centro libre", 0f, 1f, 0.4f)),
        color = 0xFF000000.toInt(), shader = true);

    val backdrop get() = group == "Fondo"

    fun new() = Effect(this, params.associate { it.key to Prop(it.def) }, color ?: 0, color2 ?: 0)
}

/** [source]: capa de audio cuyo volumen mueve a "Exprimir" (0 = se mueve solo). */
data class Effect(val type: FxType, val params: Map<String, Prop>, val color: Int = 0, val color2: Int = 0, val source: Long = 0) {
    fun prop(key: String) = params[key] ?: Prop(type.params.first { it.key == key }.def)
    fun at(key: String, local: Long) = prop(key).at(local)
    fun with(key: String, prop: Prop) = copy(params = params + (key to prop))

    fun json(): JSONObject = JSONObject().put("type", type.name).put("color", color).put("color2", color2).put("source", source)
        .put("params", JSONObject().also { o -> params.forEach { (k, v) -> o.put(k, v.toJson()) } })
}

fun effectFrom(o: JSONObject): Effect? {
    val type = FxType.entries.find { it.name == o.optString("type") } ?: return null
    val saved = o.optJSONObject("params")
    val params = type.params.associate { it.key to (saved?.optJSONObject(it.key)?.let { j -> propFrom(j) } ?: Prop(it.def)) }
    return Effect(type, params, o.optInt("color"), o.optInt("color2"), o.optLong("source"))
}

/** Cómo se mezcla una capa con lo que tiene debajo. */
enum class Blend(val label: String, val mode: BlendMode?) {
    NORMAL("Normal", null), SCREEN("Pantalla", BlendMode.SCREEN), MULTIPLY("Multiplicar", BlendMode.MULTIPLY),
    OVERLAY("Superponer", BlendMode.OVERLAY), ADD("Sumar", BlendMode.PLUS), DARKEN("Oscurecer", BlendMode.DARKEN),
    LIGHTEN("Aclarar", BlendMode.LIGHTEN), DIFFERENCE("Diferencia", BlendMode.DIFFERENCE), SOFT("Luz suave", BlendMode.SOFT_LIGHT)
}

/** Combinaciones listas de fondos. Con lazy: armarlas al cargar el archivo se cruzaría con FxType. */
val BACKDROP_PRESETS: List<Pair<String, List<Effect>>> by lazy { listOf(
    "Neón" to listOf(FxType.FLOOR.new().copy(color = 0xFFFF2BD6.toInt(), color2 = 0xFF12002B.toInt())),
    "Tecnológico" to listOf(FxType.RADIAL.new().copy(color = 0xFF0E4A6B.toInt(), color2 = 0xFF050A12.toInt()),
        FxType.PARTICLES.new().copy(color = 0xFF67E8F9.toInt())),
    "Minimalista" to listOf(FxType.RADIAL.new().copy(color = 0xFFF4F4F5.toInt(), color2 = 0xFFD4D4D8.toInt()),
        FxType.GRAIN_BG.new()),
) }

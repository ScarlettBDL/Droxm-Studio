package com.droxm.studio

import org.json.JSONArray
import org.json.JSONObject

/** Keyframe en tiempo local de la capa (ms desde su inicio). */
data class Key(val t: Long, val v: Float)

/** Propiedad animable. Sin keyframes vale [base]; la fase 3 solo agrega la UI y las curvas. */
data class Prop(val base: Float, val keys: List<Key> = emptyList()) {
    fun at(t: Long): Float {
        if (keys.isEmpty()) return base
        if (t <= keys.first().t) return keys.first().v
        for (i in 1 until keys.size) {
            val b = keys[i]
            if (t <= b.t) {
                val a = keys[i - 1]
                return a.v + (b.v - a.v) * (t - a.t) / (b.t - a.t).coerceAtLeast(1)
            }
        }
        return keys.last().v
    }
}

data class Clip(
    val id: Long, val uri: String, val isImage: Boolean,
    val srcMs: Long, val trimMs: Long, val durMs: Long,
    val width: Int, val height: Int,
)

enum class Kind { TEXT, IMAGE, RECT, CIRCLE, AUDIO }

data class Layer(
    val id: Long, val kind: Kind,
    val startMs: Long, val durMs: Long,
    val text: String = "", val uri: String = "",
    val color: Int = -1,
    val x: Prop = Prop(0.5f), val y: Prop = Prop(0.5f),
    val scale: Prop = Prop(1f), val rotation: Prop = Prop(0f), val alpha: Prop = Prop(1f),
    val trimMs: Long = 0, val srcMs: Long = 0, val volume: Float = 1f,
) {
    val endMs get() = startMs + durMs
    fun visibleAt(t: Long) = kind != Kind.AUDIO && t >= startMs && t < endMs
}

enum class Ratio(val label: String, val w: Int, val h: Int) {
    VERTICAL("9:16", 720, 1280), WIDE("16:9", 1280, 720), SQUARE("1:1", 720, 720)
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
        }))
        .put("layers", JSONArray(layers.map { l ->
            JSONObject().put("id", l.id).put("kind", l.kind.name).put("start", l.startMs).put("dur", l.durMs)
                .put("text", l.text).put("uri", l.uri).put("color", l.color)
                .put("x", l.x.json()).put("y", l.y.json()).put("s", l.scale.json())
                .put("r", l.rotation.json()).put("a", l.alpha.json())
                .put("trim", l.trimMs).put("src", l.srcMs).put("vol", l.volume.toDouble())
        }))
        .toString()

    companion object {
        fun fromJson(s: String): Project {
            val o = JSONObject(s)
            return Project(
                clips = o.getJSONArray("clips").objects().map {
                    Clip(it.getLong("id"), it.getString("uri"), it.getBoolean("img"), it.getLong("src"),
                        it.getLong("trim"), it.getLong("dur"), it.getInt("w"), it.getInt("h"))
                },
                layers = o.getJSONArray("layers").objects().map {
                    Layer(it.getLong("id"), Kind.valueOf(it.getString("kind")), it.getLong("start"), it.getLong("dur"),
                        it.getString("text"), it.getString("uri"), it.getInt("color"),
                        prop(it.getJSONObject("x")), prop(it.getJSONObject("y")), prop(it.getJSONObject("s")),
                        prop(it.getJSONObject("r")), prop(it.getJSONObject("a")),
                        it.getLong("trim"), it.getLong("src"), it.getDouble("vol").toFloat())
                },
                ratio = Ratio.valueOf(o.getString("ratio")),
            )
        }

        private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

        private fun Prop.json() = JSONObject().put("b", base.toDouble())
            .put("k", JSONArray(keys.map { JSONArray().put(it.t).put(it.v.toDouble()) }))

        private fun prop(o: JSONObject): Prop {
            val k = o.getJSONArray("k")
            return Prop(o.getDouble("b").toFloat(), (0 until k.length()).map {
                val p = k.getJSONArray(it); Key(p.getLong(0), p.getDouble(1).toFloat())
            })
        }
    }
}

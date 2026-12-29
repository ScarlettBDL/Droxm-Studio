package com.droxm.studio

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.util.Base64
import android.util.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/** Las herramientas de la IA. Todo cambio pasa por el ViewModel, así que se puede deshacer. */
class McpTools(private val vm: EditorViewModel, private val folder: File) : McpHandler {

    private class Arg(val name: String, val type: String, val help: String, val required: Boolean = false, val items: String? = null)

    private class Tool(val name: String, val help: String, val args: List<Arg> = emptyList(), val run: (JSONObject) -> JSONArray)

    private val context get() = vm.getApplication<Application>()
    private val styles by lazy { Styles(context) }

    private fun text(value: String) = JSONArray().put(JSONObject().put("type", "text").put("text", value))

    private fun <T> onMain(block: () -> T): T = runBlocking { withContext(Dispatchers.Main) { block() } }

    /** Para lo que necesita un proyecto abierto. */
    private fun edit(block: () -> String): JSONArray = text(onMain {
        require(vm.info != null) { "No hay un proyecto abierto: usá open_project o create_project" }
        block()
    })

    private fun names(values: List<Enum<*>>) = values.joinToString { it.name }

    private inline fun <reified T : Enum<T>> JSONObject.pick(key: String, current: T): T {
        if (!has(key)) return current
        return enumValues<T>().find { it.name.equals(getString(key), ignoreCase = true) }
            ?: error("$key: usá uno de ${names(enumValues<T>().toList())}")
    }

    private fun JSONObject.number(key: String, current: Float, range: ClosedFloatingPointRange<Float>): Float =
        if (has(key)) getDouble(key).toFloat().also { require(!it.isNaN()) { "$key no es un número" } }.coerceIn(range) else current

    private fun JSONObject.ms(key: String, current: Long): Long =
        if (has(key)) (getDouble(key) * 1000).toLong().coerceIn(0, 3_600_000) else current

    private fun JSONObject.color(current: Int): Int =
        if (has("color")) runCatching { android.graphics.Color.parseColor(getString("color")) }
            .getOrElse { error("color: usá el formato #RRGGBB") } else current

    private fun secs(ms: Long) = ms / 1000.0

    private fun describe(): JSONObject {
        val p = vm.project
        var at = 0L
        return JSONObject()
            .put("name", vm.info?.name).put("ratio", p.ratio.name).put("duration", secs(p.durationMs))
            .put("cursor", secs(vm.playhead))
            .put("clips", JSONArray(p.clips.map { c ->
                JSONObject().put("id", c.id).put("type", if (c.isImage) "foto" else "video")
                    .put("start", secs(at)).put("duration", secs(c.durMs)).put("speed", c.speed.toDouble())
                    .put("volume", c.volume.toDouble()).put("filter", c.filter.name).put("transition", c.transition.name)
                    .put("motion", c.motion.name).put("zoom", c.zoom.toDouble()).put("pan_x", c.panX.toDouble())
                    .put("pan_y", c.panY.toDouble()).put("angle", c.angle.toDouble()).put("trim", secs(c.trimMs))
                    .put("tilt_x", c.tiltX.toDouble()).put("tilt_y", c.tiltY.toDouble())
                    .also { at += c.durMs }
            }))
            .put("layers", JSONArray(p.layers.map { l ->
                JSONObject().put("id", l.id).put("kind", l.kind.name).put("start", secs(l.startMs))
                    .put("duration", secs(l.durMs)).put("x", l.x.base.toDouble()).put("y", l.y.base.toDouble())
                    .put("scale", l.scale.base.toDouble()).put("rotation", l.rotation.base.toDouble())
                    .put("alpha", l.alpha.base.toDouble()).put("locked", l.locked).put("hidden", l.hidden).also {
                        if (l.kind == Kind.AUDIO) it.put("volume", l.volume.toDouble()).put("trim", secs(l.trimMs))
                            .put("fade_in", secs(l.fadeInMs)).put("fade_out", secs(l.fadeOutMs))
                        if (l.kind == Kind.GROUP) it.put("children", l.children.size)
                        val keys = (l.x.keys + l.y.keys + l.scale.keys + l.rotation.keys + l.alpha.keys + l.tiltX.keys + l.tiltY.keys).map { k -> k.t }
                        if (keys.isNotEmpty()) it.put("keyframes", JSONArray(keys.distinct().sorted().map { t -> secs(l.startMs + t) }))
                        if (l.kind == Kind.TEXT) it.put("text", l.text)
                        if (l.kind == Kind.FX) it.put("effect", l.videoFx.name)
                        if (l.tiltX.base != 0f || l.tiltY.base != 0f) it.put("tilt_x", l.tiltX.base.toDouble()).put("tilt_y", l.tiltY.base.toDouble())
                        if (l.depth > 0f) it.put("depth", l.depth.toDouble())
                        if (l.spin != Spin.NONE) it.put("anim_3d", l.spin.name)
                        if (l.z != 0f) it.put("depth_z", l.z.toDouble())
                        if (l.pinned) it.put("pinned", true)
                        if (l.blend != Blend.NORMAL) it.put("blend", l.blend.name)
                        if (l.matte != 0L) it.put("matte", l.matte)
                        if (l.effects.isNotEmpty()) it.put("effects", JSONArray(l.effects.mapIndexed { i, e ->
                            JSONObject().put("index", i).put("effect", e.type.name).put("params", JSONObject().also { o ->
                                e.params.forEach { (k, v) -> o.put(k, v.base.toDouble()) }
                            })
                        }))
                        if (l.beats.isNotEmpty()) it.put("beats", JSONArray(l.beats.map { b -> secs(l.startMs + b - l.trimMs) }))
                    }
            }))
    }

    private fun addLayer(layer: Layer): String {
        vm.replace(vm.project.copy(layers = vm.project.layers + layer))
        return "Capa agregada con id ${layer.id}"
    }

    private fun JSONObject.start() = ms("start", vm.playhead)

    private val timing = listOf(
        Arg("start", "number", "Segundo en el que aparece (por defecto, el cursor)"),
        Arg("duration", "number", "Cuántos segundos dura"),
    )

    private val look = listOf(
        Arg("x", "number", "0 izquierda, 1 derecha"), Arg("y", "number", "0 arriba, 1 abajo"),
        Arg("scale", "number", "Tamaño, 1 es normal"), Arg("rotation", "number", "Grados"),
        Arg("color", "string", "#RRGGBB"),
    )

    private val shapeArgs = listOf(Arg("width", "number", "Ancho como fracción del ancho de pantalla (antes de scale)"),
        Arg("height", "number", "Alto como fracción del ancho de pantalla"), Arg("corner", "number", "Redondeo 0 a 1, solo RECT y PHONE"))

    private val textArgs = listOf(Arg("fit_width", "number", "Ajusta el texto (parte renglones o achica) a esta fracción del ancho, ej. 0.8"),Arg("font", "string", names(Font.entries)), Arg("font_name", "string", "Fuente importada (list_fonts)"),
        Arg("style", "string", names(Fx.entries)), Arg("align", "string", names(Align.entries)),
        Arg("line_spacing", "number", "Interlineado, 1 es normal"),
        Arg("anim_in", "string", names(Anim.entries)), Arg("anim_out", "string", names(Anim.entries)))

    private val threeArgs = listOf(Arg("tilt_x", "number", "3D: inclinación en grados, positivo aleja la parte de arriba"),
        Arg("tilt_y", "number", "3D: positivo aleja el lado derecho"), Arg("depth", "number", "Volumen (extrusión) 0 a 1"),
        Arg("depth_color", "string", "#RRGGBB del canto, o AUTO"), Arg("anim_3d", "string", names(Spin.entries)),
        Arg("anim_3d_amount", "number", "Cuánto se mueve SWING y FLOAT, 0.1 a 1"), Arg("speed_3d", "number", "Velocidad del movimiento 3D, 0.2 a 3"),
        Arg("depth_z", "number", "Distancia para la cámara libre: 0 a la altura del video, hasta 3 lejos, hasta -0.5 cerca"),
        Arg("pinned", "boolean", "Fija a la pantalla: la cámara no la mueve"),
        Arg("blend", "string", names(Blend.entries)), Arg("matte", "integer", "Id de otra capa: esta se ve solo dentro de ella (0 = nada)"),
        Arg("text_anim", "string", names(TextAnim.entries)), Arg("tracking", "number", "Espacio entre letras, -0.1 a 0.5"))

    private fun fontPath(name: String): String = fontsDir(context).listFiles()?.find { it.nameWithoutExtension == name }?.absolutePath
        ?: error("No existe la fuente $name: usá list_fonts o import_font")

    /** Aplica params, colores y voz a un efecto de la capa [l]. */
    private fun tune(old: Effect, a: JSONObject, l: Layer): Effect {
        var e = old
        val params = a.optJSONObject("params")
        params?.keys()?.forEach { key ->
            val p = e.type.params.find { it.key == key }
                ?: error("${e.type.name} no tiene $key: usá ${e.type.params.joinToString { it.key }}")
            val keys = params.optJSONArray(key)
            e = e.with(key, if (keys == null) Prop(params.number(key, p.def, p.min..p.max)) else
                Prop(p.def, (0 until keys.length()).map { keys.getJSONObject(it) }.map { k ->
                    Key((k.ms("time", 0) - l.startMs).coerceIn(0, l.durMs), k.number("value", p.def, p.min..p.max), k.pick("ease", Ease.LINEAR))
                }.sortedBy { it.t }.distinctBy { it.t }))
        }
        if (a.has("color")) e = e.copy(color = a.color(e.color))
        if (a.has("color2")) e = e.copy(color2 = JSONObject().put("color", a.getString("color2")).color(e.color2))
        if (a.has("voice")) e = e.copy(source = a.getLong("voice"))
        return e
    }

    private fun Layer.fitted(a: JSONObject) =
        if (a.has("fit_width")) fitText(this, vm.project, vm.renderer, a.number("fit_width", 0.8f, 0.2f..1f)) else this

    /** Aplica los argumentos comunes a una capa. */
    private fun Layer.with(a: JSONObject) = copy(
        x = if (a.has("x")) Prop(a.number("x", 0.5f, -0.5f..1.5f)) else x,
        y = if (a.has("y")) Prop(a.number("y", 0.5f, -0.5f..1.5f)) else y,
        scale = if (a.has("scale")) Prop(a.number("scale", 1f, 0.1f..8f)) else scale,
        rotation = if (a.has("rotation")) Prop(a.number("rotation", 0f, -360f..360f)) else rotation,
        alpha = if (a.has("alpha")) Prop(a.number("alpha", 1f, 0f..1f)) else alpha,
        color = a.color(color),
        startMs = a.ms("start", startMs),
        durMs = a.ms("duration", durMs).coerceAtLeast(100),
        wide = if (a.has("width")) a.number("width", 0.36f, 0.02f..4f) / 0.36f else wide,
        tall = if (a.has("height")) a.number("height", 0.36f, 0.02f..4f) / (if (kind == Kind.PHONE) 0.74f else 0.36f) else tall,
        corner = a.number("corner", corner, -1f..1f),
        align = a.pick("align", align),
        spacing = a.number("line_spacing", spacing, 0.5f..3f),
        fontUri = if (a.has("font_name")) fontPath(a.getString("font_name")) else if (a.has("font")) "" else fontUri,
        animIn = a.pick("anim_in", animIn),
        animOut = a.pick("anim_out", animOut),
        tiltX = if (a.has("tilt_x")) Prop(a.number("tilt_x", 0f, -360f..360f)) else tiltX,
        tiltY = if (a.has("tilt_y")) Prop(a.number("tilt_y", 0f, -360f..360f)) else tiltY,
        depth = a.number("depth", depth, 0f..1f),
        depthColor = if (!a.has("depth_color")) depthColor else if (a.getString("depth_color").equals("AUTO", true)) 0
            else JSONObject().put("color", a.getString("depth_color")).color(0),
        spin = a.pick("anim_3d", spin),
        spinAmount = a.number("anim_3d_amount", spinAmount, 0.1f..1f),
        rate = a.number("speed_3d", rate, 0.2f..3f),
        z = a.number("depth_z", z, -0.5f..3f),
        pinned = a.optBoolean("pinned", pinned),
        blend = a.pick("blend", blend),
        matte = if (a.has("matte")) a.getLong("matte") else matte,
        textAnim = a.pick("text_anim", textAnim),
        tracking = a.number("tracking", tracking, -0.1f..0.5f),
        font = a.pick("font", font),
        fx = a.pick("style", fx),
    )

    private val all: List<Tool> = listOf(
        Tool("list_projects", "Lista los proyectos guardados") {
            text(onMain { JSONArray(vm.projects.map { JSONObject().put("id", it.info.id).put("name", it.info.name) }).toString() })
        },
        Tool("create_project", "Crea un proyecto y lo abre",
            listOf(Arg("name", "string", "Nombre", true), Arg("ratio", "string", names(Ratio.entries)))) { a ->
            text(onMain {
                vm.close()
                vm.create(a.getString("name").take(60), a.pick("ratio", Ratio.VERTICAL), true)
                "Proyecto creado"
            })
        },
        Tool("open_project", "Abre un proyecto", listOf(Arg("id", "integer", "Id de list_projects", true))) { a ->
            text(onMain {
                val id = a.getLong("id")
                require(vm.projects.any { it.info.id == id }) { "No existe ese proyecto" }
                vm.close()
                vm.open(id)
                "Proyecto abierto"
            })
        },
        Tool("get_project", "Clips, capas y tiempos del proyecto abierto") { edit { describe().toString() } },
        Tool("see_frame", "Imagen de cómo se ve el video en un segundo", listOf(Arg("time", "number", "Segundo"))) { a ->
            // El cuadro se arma fuera del hilo de la pantalla.
            val (project, at) = onMain {
                require(vm.info != null) { "No hay un proyecto abierto" }
                require(vm.project.clips.isNotEmpty()) { "El proyecto todavía no tiene fotos ni videos" }
                vm.project to a.ms("time", vm.playhead).coerceAtMost(vm.project.durationMs)
            }
            val frame = vm.frame(project, at)
            val small = Bitmap.createScaledBitmap(frame, frame.width / 2, frame.height / 2, true)
            val bytes = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
            JSONArray().put(JSONObject().put("type", "image").put("mimeType", "image/jpeg")
                .put("data", Base64.encodeToString(bytes, Base64.NO_WRAP)))
        },
        Tool("add_text", "Agrega un texto (\\n separa líneas)", listOf(Arg("text", "string", "El texto", true)) + timing + look + textArgs + threeArgs) { a ->
            edit { addLayer(Layer(vm.nextId(), Kind.TEXT, a.start(), 3000, text = a.getString("text").take(500)).with(a).fitted(a)) }
        },
        Tool("add_shape", "Agrega una figura o un marco de celular (PHONE)",
            listOf(Arg("shape", "string", "RECT, CIRCLE, TRIANGLE, STAR, HEART, ARROW o PHONE", true),
                Arg("screen", "string", "Solo PHONE: id de una imagen de la galería para la pantalla")) + timing + look + shapeArgs + threeArgs) { a ->
            edit {
                val kind = a.pick("shape", Kind.RECT)
                require(kind in listOf(Kind.RECT, Kind.CIRCLE, Kind.TRIANGLE, Kind.STAR, Kind.HEART, Kind.ARROW, Kind.PHONE)) { "shape no válida" }
                val screen = if (kind == Kind.PHONE && a.has("screen")) gallery(a.getString("screen"), "image").toString() else ""
                val color = if (kind == Kind.PHONE) 0xFF15151C.toInt() else 0xFF8B5CF6.toInt()
                addLayer(Layer(vm.nextId(), kind, a.start(), 3000, color = color, uri = screen).with(a))
            }
        },
        Tool("add_image", "Superpone una imagen mandada en base64 (PNG o JPG)",
            listOf(Arg("data", "string", "La imagen en base64", true)) + timing + look + threeArgs) { a ->
            val bytes = Base64.decode(a.getString("data").substringAfter("base64,"), Base64.DEFAULT)
            require(BitmapFactory.decodeByteArray(bytes, 0, bytes.size) != null) { "Eso no es una imagen" }
            edit {
                folder.mkdirs()
                val file = File(folder, "ia_${vm.nextId()}.img").apply { writeBytes(bytes) }
                addLayer(Layer(vm.nextId(), Kind.IMAGE, a.start(), 3000, uri = Uri.fromFile(file).toString()).with(a))
            }
        },
        Tool("add_background", "Agrega al final un clip de color liso o degradado",
            listOf(Arg("color", "string", "#RRGGBB", true), Arg("color2", "string", "Segundo color del degradado"),
                Arg("duration", "number", "Segundos (3 por defecto)"))) { a ->
            edit {
                val from = a.color(0)
                val to = if (a.has("color2")) JSONObject().put("color", a.getString("color2")).color(from) else from
                vm.addBackground(from, to)
                val added = vm.project.clips.last()
                vm.replace(vm.project.copy(clips = vm.project.clips.dropLast(1) + added.copy(durMs = a.ms("duration", 3000).coerceIn(100, 600_000))))
                "Fondo agregado con id ${vm.project.clips.last().id}"
            }
        },
        Tool("add_effect", "Agrega un efecto de video como capa (los que terminan en 3D inclinan o giran el video en perspectiva)",
            listOf(Arg("effect", "string", names(VideoFx.entries), true), Arg("amount", "number", "Intensidad de 0.1 a 1"),
                Arg("speed", "number", "Velocidad de los efectos 3D, 0.2 a 3")) + timing) { a ->
            edit {
                require(vm.project.clips.isNotEmpty()) { "Primero hace falta una foto o un video" }
                require(a.has("effect")) { "Falta effect" }
                val start = a.start()
                addLayer(Layer(vm.nextId(), Kind.FX, start, a.ms("duration", 2500).coerceAtLeast(100),
                    videoFx = a.pick("effect", VideoFx.SHAKE), amount = a.number("amount", 0.7f, 0.1f..1f),
                    rate = a.number("speed", 1f, 0.2f..3f)))
            }
        },
        Tool("add_camera", "Cámara libre como la de Alight Motion: mueve, acerca, gira e inclina toda la escena (no los subtítulos). " +
            "x, y = hacia dónde mira (0.5 centro), scale = zoom. Animala con set_keyframes sobre su id; con depth_z en las capas hay parallax",
            timing + listOf(Arg("x", "number", "0.5 es el centro"), Arg("y", "number", "0.5 es el centro"), Arg("scale", "number", "Zoom, 1 es normal"),
                Arg("rotation", "number", "Grados"), Arg("tilt_x", "number", "Inclinación vertical"), Arg("tilt_y", "number", "Inclinación horizontal"))) { a ->
            edit {
                require(vm.project.clips.isNotEmpty()) { "Primero hace falta una foto o un video" }
                val start = a.ms("start", 0)
                addLayer(Layer(vm.nextId(), Kind.CAMERA, start, a.ms("duration", vm.project.durationMs - start).coerceAtLeast(100)).with(a))
            }
        },
        Tool("list_layer_effects", "Efectos que se pueden apilar en una capa (y los de fondo), con sus parámetros y rangos") {
            text(FxType.entries.joinToString("\n") { t ->
                "${t.name} (${t.label}, ${t.group}): " + t.params.joinToString { "${it.key} ${it.min}..${it.max} [${it.def}]" } +
                    (if (t.color != null) " color" else "") + (if (t.color2 != null) " color2" else "")
            })
        },
        Tool("layer_effect", "Agrega, cambia o quita un efecto apilado en una capa. Sin index agrega effect; con index lo cambia. " +
            "Para que un personaje (imagen) hable con una voz: effect=SQUEEZE y voice=id de la capa de audio",
            listOf(Arg("id", "integer", "Id de la capa", true), Arg("effect", "string", "Nombre de list_layer_effects"),
                Arg("index", "integer", "Posición del efecto a cambiar (get_project)"), Arg("remove", "boolean", "Quitar el de index"),
                Arg("params", "object", "parámetro: número, o lista de keyframes [{time (segundo del video), value, ease}]"),
                Arg("color", "string", "#RRGGBB"), Arg("color2", "string", "#RRGGBB"), Arg("voice", "integer", "Solo SQUEEZE: id del audio"))) { a ->
            edit {
                val l = layer(a.getLong("id"))
                val list = l.effects.toMutableList()
                val index = if (a.has("index")) a.getInt("index") else -1
                if (index >= 0) require(index < list.size) { "No hay un efecto en esa posición" }
                if (a.optBoolean("remove")) {
                    require(index >= 0) { "Falta index" }
                    list.removeAt(index)
                } else {
                    val type = FxType.entries.find { it.name.equals(a.optString("effect"), true) }
                    require(index >= 0 || type != null) { "effect: usá uno de ${names(FxType.entries)}" }
                    val old = if (index >= 0) list[index] else type!!.new()
                    val new = tune(old, a, l)
                    if (index >= 0) list[index] = new else list.add(new)
                }
                swap(l.id) { it.copy(effects = list) }
                "Efectos de la capa: ${list.mapIndexed { i, e -> "$i ${e.type.name}" }}"
            }
        },
        Tool("add_backdrop", "Fondo generado y animado (debajo de todas las capas). effect de tipo Fondo, o preset: " +
            BACKDROP_PRESETS.joinToString { it.first },
            listOf(Arg("effect", "string", names(FxType.entries.filter { it.backdrop })), Arg("preset", "string", "Combinación lista"),
                Arg("params", "object", "Como en layer_effect"), Arg("color", "string", "#RRGGBB"), Arg("color2", "string", "#RRGGBB"),
                Arg("alpha", "number", "Opacidad 0 a 1"), Arg("blend", "string", names(Blend.entries))) + timing) { a ->
            edit {
                require(vm.project.clips.isNotEmpty()) { "Primero hace falta un clip (add_background sirve)" }
                val start = a.ms("start", 0)
                val length = a.ms("duration", vm.project.durationMs - start).coerceAtLeast(100)
                val effects = if (a.has("preset")) BACKDROP_PRESETS.find { it.first.equals(a.getString("preset"), true) }?.second
                    ?: error("preset: usá ${BACKDROP_PRESETS.joinToString { it.first }}")
                else {
                    val type = FxType.entries.find { it.backdrop && it.name.equals(a.optString("effect"), true) }
                        ?: error("effect: usá uno de ${names(FxType.entries.filter { it.backdrop })}")
                    listOf(type.new())
                }
                val blank = Layer(0, Kind.BACKDROP, start, length)
                val layers = effects.map { e ->
                    Layer(vm.nextId(), Kind.BACKDROP, start, length, alpha = Prop(a.number("alpha", 1f, 0f..1f)),
                        blend = a.pick("blend", Blend.NORMAL), effects = listOf(if (a.has("preset")) e else tune(e, a, blank)))
                }
                vm.replace(vm.project.copy(layers = layers + vm.project.layers))
                "Fondo agregado con ids ${layers.joinToString { it.id.toString() }}"
            }
        },
        Tool("add_sound", "Agrega un sonido incluido",
            listOf(Arg("sound", "string", names(Sound.entries), true), Arg("start", "number", "Segundo"))) { a ->
            edit {
                require(vm.project.clips.isNotEmpty()) { "Primero hace falta una foto o un video" }
                require(a.has("sound")) { "Falta sound" }
                vm.seek(a.start())
                vm.addSound(a.pick("sound", Sound.POP))
                "Sonido agregado con id ${vm.project.layers.last().id}"
            }
        },
        Tool("edit_layer", "Cambia una capa; solo se toca lo que mandes",
            listOf(Arg("id", "integer", "Id de la capa", true), Arg("text", "string", "Texto nuevo"),
                Arg("alpha", "number", "Opacidad de 0 a 1"), Arg("volume", "number", "Volumen de 0 a 1"),
                Arg("trim", "number", "Audio y video: segundo del archivo donde empieza"),
                Arg("fade_in", "number", "Audio: segundos de entrada suave"), Arg("fade_out", "number", "Audio: segundos de salida suave"),
                Arg("hidden", "boolean", "Ocultar o silenciar"), Arg("locked", "boolean", "Bloquear"),
                Arg("mask", "string", names(Mask.entries)), Arg("chroma", "string", "#RRGGBB que se vuelve transparente, o NONE")) +
                timing + look + shapeArgs + textArgs + threeArgs) { a ->
            edit {
                val id = a.getLong("id")
                val layer = vm.project.layers.find { it.id == id } ?: error("No existe esa capa")
                require(!layer.locked || (a.has("locked") && !a.getBoolean("locked"))) { "La capa está bloqueada" }
                var new = layer.with(a).copy(volume = a.number("volume", layer.volume, 0f..1f))
                if (a.has("text")) new = new.copy(text = a.getString("text").take(500))
                new = new.copy(locked = a.optBoolean("locked", new.locked), hidden = a.optBoolean("hidden", new.hidden),
                    mask = a.pick("mask", new.mask), fadeInMs = a.ms("fade_in", new.fadeInMs), fadeOutMs = a.ms("fade_out", new.fadeOutMs),
                    trimMs = if (a.has("trim") && new.kind.hasSource()) a.ms("trim", new.trimMs).coerceAtMost(new.srcMs - 100) else new.trimMs,
                    chroma = if (!a.has("chroma")) new.chroma else if (a.getString("chroma").equals("NONE", true)) 0
                        else JSONObject().put("color", a.getString("chroma")).color(0))
                // El largo no puede pasarse del archivo.
                if (new.kind.hasSource()) new = new.copy(durMs = minOf(new.durMs, new.srcMs - new.trimMs))
                new = new.fitted(a)
                vm.replace(vm.project.copy(layers = vm.project.layers.map { if (it.id == id) new else it }))
                "Capa actualizada"
            }
        },
        Tool("edit_clip", "Cambia una foto o video de la pista principal",
            listOf(Arg("id", "integer", "Id del clip", true), Arg("duration", "number", "Segundos"),
                Arg("speed", "number", "0.25 a 4, solo video"), Arg("volume", "number", "0 a 1"),
                Arg("filter", "string", names(Filter.entries)), Arg("transition", "string", names(Transition.entries)),
                Arg("transition_duration", "number", "Segundos a cada lado del corte, 0.1 a 2"),
                Arg("motion", "string", names(Motion.entries)), Arg("brightness", "number", "-1 a 1"),
                Arg("contrast", "number", "0.5 a 1.5"), Arg("saturation", "number", "0 a 2"),
                Arg("exposure", "number", "-1 a 1"), Arg("temperature", "number", "-1 a 1"), Arg("tint", "number", "-1 a 1"),
                Arg("filter_amount", "number", "0 a 1"), Arg("zoom", "number", "Encuadre: 1 a 6 acerca (recorta); menos de 1 achica"),
                Arg("pan_x", "number", "Corrimiento horizontal, fracción de pantalla"), Arg("pan_y", "number", "Corrimiento vertical"),
                Arg("angle", "number", "Giro libre en grados"), Arg("tilt_x", "number", "3D: -60 a 60 grados, positivo aleja la parte de arriba"),
                Arg("tilt_y", "number", "3D: -60 a 60, positivo aleja la derecha"), Arg("turn", "integer", "Cuartos de vuelta 0 a 3"),
                Arg("mirror", "boolean", "Espejar"), Arg("trim", "number", "Segundo del archivo donde empieza (video)"))) { a ->
            edit {
                val id = a.getLong("id")
                val c = vm.project.clips.find { it.id == id } ?: error("No existe ese clip")
                val speed = if (c.isImage) 1f else a.number("speed", c.speed, 0.25f..4f)
                var dur = if (speed != c.speed) (c.durMs * c.speed / speed).toLong() else c.durMs
                if (a.has("duration")) dur = a.ms("duration", dur)
                val max = if (c.isImage) c.srcMs else ((c.srcMs - c.trimMs) / speed).toLong()
                val new = c.copy(speed = speed, durMs = dur.coerceIn(100, maxOf(max, 100)),
                    volume = a.number("volume", c.volume, 0f..1f), filter = a.pick("filter", c.filter),
                    transition = a.pick("transition", c.transition), motion = a.pick("motion", c.motion),
                    bright = a.number("brightness", c.bright, -1f..1f), contrast = a.number("contrast", c.contrast, 0.5f..1.5f),
                    saturation = a.number("saturation", c.saturation, 0f..2f),
                    exposure = a.number("exposure", c.exposure, -1f..1f), temp = a.number("temperature", c.temp, -1f..1f),
                    tint = a.number("tint", c.tint, -1f..1f), filterAmount = a.number("filter_amount", c.filterAmount, 0f..1f),
                    zoom = a.number("zoom", c.zoom, 0.1f..6f), panX = a.number("pan_x", c.panX, -1f..1f),
                    panY = a.number("pan_y", c.panY, -1f..1f), angle = a.number("angle", c.angle, -360f..360f),
                    tiltX = a.number("tilt_x", c.tiltX, -60f..60f), tiltY = a.number("tilt_y", c.tiltY, -60f..60f),
                    turn = if (a.has("turn")) a.getInt("turn").mod(4) else c.turn, mirror = a.optBoolean("mirror", c.mirror),
                    trimMs = if (a.has("trim") && !c.isImage) a.ms("trim", c.trimMs).coerceAtMost(c.srcMs - 100) else c.trimMs,
                    transMs = a.ms("transition_duration", c.transMs).coerceIn(100, 2000))
                    // Lo que dura no puede pasarse del archivo.
                    .let { if (it.isImage) it else it.copy(durMs = minOf(it.durMs, ((it.srcMs - it.trimMs) / it.speed).toLong())) }
                vm.replace(vm.project.copy(clips = vm.project.clips.map { if (it.id == id) new else it }))
                "Clip actualizado"
            }
        },
        Tool("split", "Divide en dos una capa (con id) o el clip que esté en ese segundo (sin id)",
            listOf(Arg("time", "number", "Segundo del corte", true), Arg("id", "integer", "Id de la capa"))) { a ->
            edit {
                require(a.has("time")) { "Falta time" }
                vm.select(null)
                if (a.has("id")) vm.select(a.getLong("id"))
                vm.seek(a.ms("time", 0))
                val before = vm.project
                vm.split()
                require(vm.project != before) { "No se pudo dividir en ese punto" }
                "Dividido"
            }
        },
        Tool("delete", "Borra un clip o una capa", listOf(Arg("id", "integer", "Id", true))) { a ->
            edit {
                val id = a.getLong("id")
                require(vm.project.layers.none { it.id == id && it.locked }) { "La capa está bloqueada" }
                require(vm.project.layers.any { it.id == id } || vm.project.clips.any { it.id == id }) { "No existe ese id" }
                vm.replace(vm.project.copy(clips = vm.project.clips.filterNot { it.id == id },
                    layers = vm.project.layers.filterNot { it.id == id }))
                vm.select(null)
                "Borrado"
            }
        },
        Tool("undo", "Deshace el último cambio") { edit { vm.undo(); "Hecho" } },
        Tool("export", "Exporta a la galería del celular; seguí el avance con get_status",
            listOf(Arg("gif", "boolean", "true para un GIF de hasta 15 s"), Arg("resolution", "string", "720p, 1080p o 4K"),
                Arg("fps", "integer", "15, 24 o 30. En videos solo puede bajar los cuadros, no inventarlos"))) { a ->
            edit {
                require(vm.project.clips.isNotEmpty()) { "El proyecto está vacío" }
                require(vm.exporting == null) { "Ya se está exportando" }
                val quality = if (!a.has("resolution")) -1 else listOf("720p", "1080p", "4k").indexOf(a.getString("resolution").lowercase())
                require(!a.has("resolution") || quality >= 0) { "resolution: usá 720p, 1080p o 4K" }
                val fps = a.optInt("fps", 0)
                require(fps == 0 || fps in listOf(15, 24, 30)) { "fps: usá 15, 24 o 30" }
                vm.message = null
                vm.export(a.optBoolean("gif"), quality, fps)
                "Exportación iniciada: consultá get_status"
            }
        },
        Tool("get_status", "Exportación en curso, resultado de la última (éxito, archivo o error) y tareas largas") {
            text(onMain {
                val last = vm.lastExport?.let {
                    JSONObject().put("ok", it.ok).put("file", it.file ?: JSONObject.NULL).put("error", it.error ?: JSONObject.NULL)
                }
                JSONObject().put("exporting", vm.exporting ?: JSONObject.NULL).put("last_export", last ?: JSONObject.NULL)
                    .put("working", vm.working ?: JSONObject.NULL).put("message", vm.message ?: JSONObject.NULL).toString()
            })
        },
    ) + extras()

    // --- Galería, audio, animación, lotes y estilos ---

    private fun Kind.hasSource() = this == Kind.AUDIO || this == Kind.VIDEO

    private fun gallery(id: String, expected: String): Uri {
        require(canReadMedia(context)) { NO_GALLERY }
        val (type, uri) = mediaUri(id)
        require(type == expected) { "$id no es de tipo $expected" }
        return uri
    }

    private fun image(bitmap: Bitmap): JSONArray {
        val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
        return JSONArray().put(JSONObject().put("type", "image").put("mimeType", "image/jpeg")
            .put("data", Base64.encodeToString(bytes, Base64.NO_WRAP)))
    }

    private fun JSONObject.ids(key: String): List<Long> {
        val list = optJSONArray(key) ?: error("Falta $key (una lista de ids)")
        return (0 until list.length()).map { list.getLong(it) }
    }

    private fun projectOpen() = require(vm.info != null) { "No hay un proyecto abierto: usá open_project o create_project" }

    private fun layer(id: Long, vararg kinds: Kind): Layer {
        projectOpen()
        val l = vm.project.layers.find { it.id == id } ?: error("No existe la capa $id")
        require(!l.locked) { "La capa está bloqueada" }
        require(kinds.isEmpty() || l.kind in kinds) { "La capa $id no sirve para esto (hace falta ${kinds.joinToString()})" }
        return l
    }

    private fun swap(id: Long, change: (Layer) -> Layer) =
        vm.replace(vm.project.copy(layers = vm.project.layers.map { if (it.id == id) change(it) else it }))

    /** Guarda el audio procesado y lo pone en lugar del original. */
    private fun replaceSound(id: Long, pcm: Pcm) {
        val file = File(folder.parentFile, "voice").apply { mkdirs() }.resolve("ai_${vm.nextId()}.wav")
        writeWav(pcm, file)
        onMain { swap(id) { it.copy(uri = Uri.fromFile(file).toString()) } }
    }

    private fun addSoundAt(uri: Uri, start: Long): Layer {
        require(vm.project.clips.isNotEmpty()) { "Primero hace falta una foto o un video" }
        val before = vm.project.layers.size
        vm.addAudio(uri, start.coerceAtMost(vm.project.durationMs - 100).coerceAtLeast(0))
        require(vm.project.layers.size > before) { vm.message ?: "No se pudo agregar el audio" }
        return vm.project.layers.last()
    }

    private fun frames(a: JSONObject): JSONArray {
        val (project, from, to) = onMain {
            projectOpen()
            require(vm.project.clips.isNotEmpty()) { "El proyecto todavía no tiene fotos ni videos" }
            val end = vm.project.durationMs
            Triple(vm.project, a.ms("from", 0).coerceAtMost(end - 1), a.ms("to", end).coerceAtMost(end))
        }
        val mode = a.optString("mode", "grid").lowercase()
        require(mode in listOf("grid", "smart", "onion")) { "mode: usá grid, smart u onion" }
        val size = a.optInt("size", 0)
        if (mode == "onion") {
            val count = a.optInt("count", 5).coerceIn(2, 10)
            val result = onionSkin(project, from, to, count) { vm.frame(project, it) }
            val width = if (size > 0) size.coerceIn(120, 720) else result.width / 2
            return image(Bitmap.createScaledBitmap(result, width, width * result.height / result.width, true))
        }
        fun label(t: Long) = String.format(java.util.Locale.US, "%.2f s", t / 1000.0)
        val times = if (mode == "smart") {
            val moments = keyMoments(project).filter { it.first in from..to }
            // Los cortes y entradas primero; los del medio se descartan si no entran.
            moments.sortedBy { if (it.second.startsWith("medio")) 1 else 0 }.take(a.optInt("count", 12).coerceIn(2, MAX_FRAMES))
                .sortedBy { it.first }.map { it.first to "${label(it.first)} ${it.second}" }
        } else {
            var step = a.ms("step", 500).coerceAtLeast(50)
            val span = (to - from).coerceAtLeast(0)
            val max = a.optInt("count", MAX_FRAMES).coerceIn(2, MAX_FRAMES)
            if (span / step + 1 > max) step = span / (max - 1) + 1
            (from..to step step).map { it.coerceAtMost(project.durationMs - 1) }.distinct().map { it to label(it) }
        }
        require(times.isNotEmpty()) { "to tiene que ser mayor que from" }
        val cell = if (size > 0) size.coerceIn(120, 720) else if (mode == "smart") 300 else 180
        val cells = times.map { (t, name) ->
            val frame = vm.frame(project, t)
            name to Bitmap.createScaledBitmap(frame, cell, cell * project.ratio.h / project.ratio.w, true)
        }
        return image(contactSheet(cells, cell, project.ratio))
    }

    private fun importMedia(a: JSONObject): JSONArray {
        val list = a.optJSONArray("media") ?: error("Falta media (una lista de ids de list_media)")
        require(list.length() in 1..30) { "Importá de 1 a 30 archivos por vez" }
        val overlay = a.optString("as", "clip").equals("overlay", true)
        onMain { projectOpen(); if (overlay) require(vm.project.clips.isNotEmpty()) { "Primero agregá un video o foto de fondo" } }
        val ids = (0 until list.length()).map { list.getString(it) }
        if (!overlay) {
            val clips = ids.map { id ->
                val type = mediaUri(id).first
                require(type != "audio") { "Para música usá add_music" }
                val clip = vm.clipFor(gallery(id, type), type == "image")
                if (type == "image" && a.has("duration")) clip.copy(durMs = a.ms("duration", 3000).coerceIn(100, 600_000)) else clip
            }
            onMain { vm.addClips(clips) }
            return text("Clips agregados con ids ${clips.joinToString { it.id.toString() }}")
        }
        val added = ids.map { id ->
            val type = mediaUri(id).first
            require(type != "audio") { "Para música usá add_music" }
            val uri = gallery(id, type)
            if (type == "image") onMain {
                addLayer(Layer(vm.nextId(), Kind.IMAGE, a.start(), a.ms("duration", 3000).coerceAtLeast(100), uri = uri.toString()).with(a))
            } else {
                val (length, sound) = vm.probe(uri)
                val dur = minOf(length, PIP_MAX_MS)
                val dir = File(folder.parentFile, "pip/${vm.nextId()}")
                extractFrames(context, uri.toString(), dir, dur)
                onMain {
                    val start = a.start().coerceAtMost(vm.project.durationMs - 100).coerceAtLeast(0)
                    val shown = minOf(a.ms("duration", dur), dur, vm.project.durationMs - start).coerceAtLeast(100)
                    val extra = if (sound) listOf(Layer(vm.nextId(), Kind.AUDIO, start, shown, uri = uri.toString(), srcMs = length)) else emptyList()
                    val video = Layer(vm.nextId(), Kind.VIDEO, start, shown, uri = dir.absolutePath, srcMs = dur, scale = Prop(1.2f))
                        .with(a).copy(durMs = shown)
                    vm.replace(vm.project.copy(layers = vm.project.layers + extra + video))
                    "Video superpuesto con id ${video.id}"
                }
            }
        }
        return text(added.joinToString("; "))
    }

    private fun keyframes(a: JSONObject): String {
        val l = layer(a.getLong("id"))
        val list = a.optJSONArray("keys")
        val clear = a.optBoolean("clear")
        require(clear || (list != null && list.length() > 0)) { "Falta keys" }
        var new = if (clear) l.copy(x = l.x.copy(keys = emptyList()), y = l.y.copy(keys = emptyList()),
            scale = l.scale.copy(keys = emptyList()), rotation = l.rotation.copy(keys = emptyList()),
            alpha = l.alpha.copy(keys = emptyList()),
            tiltX = l.tiltX.copy(keys = emptyList()), tiltY = l.tiltY.copy(keys = emptyList()),
            gain = l.gain.copy(keys = emptyList())) else l
        val entries = (0 until (list?.length() ?: 0)).map { list!!.getJSONObject(it) }
        fun prop(name: String, current: Prop, range: ClosedFloatingPointRange<Float>): Prop {
            val keys = entries.filter { it.has(name) }.map { k ->
                require(k.has("time")) { "Cada keyframe necesita time" }
                val curve = k.optJSONArray("bezier")
                val bezier = if (curve == null) Bezier() else Bezier(curve.getDouble(0).toFloat(), curve.getDouble(1).toFloat(),
                    curve.getDouble(2).toFloat(), curve.getDouble(3).toFloat())
                Key((k.ms("time", 0) - l.startMs).coerceIn(0, l.durMs), k.number(name, 0f, range),
                    if (curve != null) Ease.CUSTOM else k.pick("ease", Ease.LINEAR), bezier)
            }.sortedBy { it.t }.distinctBy { it.t }
            return if (keys.isEmpty()) current else current.copy(keys = keys)
        }
        new = new.copy(x = prop("x", new.x, -1f..2f), y = prop("y", new.y, -1f..2f), scale = prop("scale", new.scale, 0f..10f),
            rotation = prop("rotation", new.rotation, -3600f..3600f), alpha = prop("alpha", new.alpha, 0f..1f),
            tiltX = prop("tilt_x", new.tiltX, -3600f..3600f), tiltY = prop("tilt_y", new.tiltY, -3600f..3600f),
            gain = prop("volume", new.gain, 0f..2f))
        swap(l.id) { new }
        return "Animación guardada"
    }

    private fun extras(): List<Tool> = listOf(
        Tool("list_media", "Fotos, videos o música de la galería del celular, lo más nuevo primero",
            listOf(Arg("type", "string", "video, image o audio", true), Arg("search", "string", "Parte del nombre"),
                Arg("limit", "integer", "Hasta 100 (30 por defecto)"), Arg("offset", "integer", "Cuántos saltear"))) { a ->
            require(canReadMedia(context)) { NO_GALLERY }
            val found = listMedia(context, a.getString("type"), a.optString("search"), a.optInt("limit", 30).coerceIn(1, 100),
                a.optInt("offset", 0).coerceAtLeast(0))
            text(JSONArray(found.map {
                JSONObject().put("media", it.id).put("name", it.name).put("duration", secs(it.durationMs))
                    .put("width", it.width).put("height", it.height)
                    .put("date", java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(it.added * 1000)))
            }).toString())
        },
        Tool("media_preview", "Miniatura de una foto o video de la galería", listOf(Arg("media", "string", "Id de list_media", true))) { a ->
            require(canReadMedia(context)) { NO_GALLERY }
            image(context.contentResolver.loadThumbnail(mediaUri(a.getString("media")).second, Size(360, 360), null))
        },
        Tool("import_media", "Agrega fotos o videos de la galería: como clips al final, o superpuestos",
            listOf(Arg("media", "array", "Ids de list_media, en orden", true, "string"), Arg("as", "string", "clip (por defecto) u overlay"),
                Arg("duration", "number", "Segundos (fotos y superpuestos)"), Arg("start", "number", "Solo overlay: segundo"),
                Arg("x", "number", "Solo overlay"), Arg("y", "number", "Solo overlay"), Arg("scale", "number", "Solo overlay"))) { a -> importMedia(a) },
        Tool("add_music", "Agrega una pista de audio desde la galería (o el sonido de un video)",
            listOf(Arg("media", "string", "Id de audio o video de list_media", true), Arg("start", "number", "Segundo donde entra"),
                Arg("duration", "number", "Cuánto suena"), Arg("trim", "number", "Desde qué segundo del archivo"),
                Arg("volume", "number", "0 a 1"), Arg("fade_in", "number", "Segundos"), Arg("fade_out", "number", "Segundos"))) { a ->
            edit {
                val type = mediaUri(a.getString("media")).first
                require(type != "image") { "Una imagen no tiene audio" }
                val added = addSoundAt(gallery(a.getString("media"), type), a.ms("start", 0))
                val trim = a.ms("trim", 0).coerceAtMost(added.srcMs - 100)
                val room = minOf(added.srcMs - trim, vm.project.durationMs - added.startMs)
                swap(added.id) {
                    it.copy(trimMs = trim, durMs = minOf(a.ms("duration", room), room).coerceAtLeast(100),
                        volume = a.number("volume", 1f, 0f..1f), fadeInMs = a.ms("fade_in", 0), fadeOutMs = a.ms("fade_out", 0))
                }
                "Música agregada con id ${added.id}"
            }
        },
        Tool("beats", "Detecta los golpes del ritmo de una pista y devuelve en qué segundos caen",
            listOf(Arg("id", "integer", "Id de la capa de audio", true))) { a ->
            val l = onMain { layer(a.getLong("id"), Kind.AUDIO) }
            val found = findBeats(decodeAudio(context, l.uri))
            onMain { swap(l.id) { it.copy(beats = found) } }
            text(JSONArray(found.filter { it - l.trimMs in 0..l.durMs }.map { secs(l.startMs + it - l.trimMs) }).toString())
        },
        Tool("cut_to_beats", "Ajusta la duración de los clips para que cada corte caiga en un golpe (corré beats antes)",
            listOf(Arg("id", "integer", "Id de la capa de audio", true), Arg("every", "integer", "Cortar cada cuántos golpes (1)"))) { a ->
            edit {
                val music = layer(a.getLong("id"), Kind.AUDIO)
                require(music.beats.isNotEmpty()) { "Primero usá beats en esa pista" }
                val every = a.optInt("every", 1).coerceIn(1, 32)
                val times = music.beats.map { music.startMs + it - music.trimMs }.filter { it in music.startMs..music.endMs }
                var at = 0L
                val clips = vm.project.clips.map { c ->
                    val target = times.filter { it - at >= 400 }.getOrNull(every - 1)
                    val max = if (c.isImage) c.srcMs else ((c.srcMs - c.trimMs) / c.speed).toLong()
                    val dur = if (target == null) c.durMs else minOf(target - at, max)
                    at += dur
                    c.copy(durMs = dur)
                }
                vm.replace(vm.project.copy(clips = clips))
                "Clips ajustados al ritmo"
            }
        },
        Tool("see_frames", "Cuadros del video en una grilla. mode=smart (recomendado primero) muestra cortes, entradas, salidas y " +
            "transiciones en grande; onion superpone instantes y dibuja trayectorias para juzgar el movimiento",
            listOf(Arg("from", "number", "Segundo inicial"), Arg("to", "number", "Segundo final"),
                Arg("step", "number", "Cada cuántos segundos (0.5). Máximo 24 cuadros"), Arg("mode", "string", "grid, smart u onion"),
                Arg("count", "integer", "Cuántos cuadros como mucho (menos cuadros, más fáciles de ver)"),
                Arg("size", "integer", "Ancho en píxeles de cada cuadro, 120 a 720"))) { a -> frames(a) },
        Tool("check_layout", "Avisa de textos cortados, tapados por TikTok/Reels o superpuestos. Usalo antes de exportar") {
            val project = onMain { projectOpen(); vm.project }
            val found = layoutWarnings(project, vm.renderer)
            text(if (found.isEmpty()) "Sin problemas de textos" else found.joinToString("\n"))
        },
        Tool("audio_report", "Como escuchar el video: niveles cada medio segundo, sonidos pisados, volumen excesivo, silencios " +
            "y una imagen de la forma de onda con cortes y textos") {
            val project = onMain { projectOpen(); require(vm.project.clips.isNotEmpty()) { "El proyecto está vacío" }; vm.project }
            val (report, wave) = audioReport(context, project)
            image(wave).put(JSONObject().put("type", "text").put("text", report.toString()))
        },
        Tool("set_keyframes", "Anima posición, tamaño, giro, opacidad e inclinación 3D de una capa. Reemplaza los keyframes de cada propiedad que mandes",
            listOf(Arg("id", "integer", "Id de la capa", true),
                Arg("keys", "array", "Objetos {time (segundo del video), x, y, scale, rotation, alpha, tilt_x, tilt_y, volume (solo audio, 0 a 2), ease: " + names(Ease.entries) +
                    ", bezier: [x1,y1,x2,y2]}. ease rige hasta el keyframe siguiente", false, "object"),
                Arg("clear", "boolean", "Quitar antes toda la animación"))) { a -> edit { keyframes(a) } },
        Tool("batch", "Hace muchos cambios en una sola llamada y se deshacen juntos. Si uno falla, no queda ninguno",
            listOf(Arg("operations", "array", "Objetos {tool, arguments}, hasta 100", true, "object"))) { a ->
            val list = a.optJSONArray("operations") ?: error("Falta operations")
            require(list.length() in 1..100) { "Mandá de 1 a 100 operaciones" }
            onMain { projectOpen(); vm.beginBatch() }
            val results = JSONArray()
            var ok = false
            try {
                for (i in 0 until list.length()) {
                    val op = list.getJSONObject(i)
                    val name = op.getString("tool")
                    require(name !in NOT_IN_BATCH) { "$name no se puede usar dentro de batch" }
                    require(name != "add_subtitles" || op.optJSONObject("arguments")?.has("words") == true) {
                        "Dentro de batch, add_subtitles necesita words (los automáticos tardan)"
                    }
                    val out = runCatching { call(name, op.optJSONObject("arguments") ?: JSONObject()) }
                        .getOrElse { error("Falló la operación ${i + 1} ($name): ${it.message}. No se aplicó ningún cambio") }
                    results.put(out.getJSONObject(0).optString("text", "ok"))
                }
                ok = true
            } finally {
                onMain { vm.endBatch(ok) }
            }
            text(results.toString())
        },
        Tool("duplicate", "Copia un clip (queda al lado) o una capa",
            listOf(Arg("id", "integer", "Id", true), Arg("start", "number", "Solo capas: segundo de la copia"))) { a ->
            edit {
                val id = a.getLong("id")
                val clips = vm.project.clips.toMutableList()
                val i = clips.indexOfFirst { it.id == id }
                if (i >= 0) {
                    val copy = clips[i].copy(id = vm.nextId())
                    clips.add(i + 1, copy)
                    vm.replace(vm.project.copy(clips = clips))
                    "Copia con id ${copy.id}"
                } else {
                    val l = layer(id)
                    addLayer(l.copy(id = vm.nextId(), startMs = a.ms("start", l.startMs)))
                }
            }
        },
        Tool("reorder", "Cambia el orden. Clips: index. Capas: to decide qué queda adelante",
            listOf(Arg("id", "integer", "Id", true), Arg("index", "integer", "Solo clips: posición desde 0"),
                Arg("to", "string", "Solo capas: front, back, forward o backward"))) { a ->
            edit {
                val id = a.getLong("id")
                val clips = vm.project.clips.toMutableList()
                val i = clips.indexOfFirst { it.id == id }
                if (i >= 0) {
                    require(a.has("index")) { "Falta index" }
                    val c = clips.removeAt(i)
                    clips.add(a.getInt("index").coerceIn(0, clips.size), c)
                    vm.replace(vm.project.copy(clips = clips))
                } else {
                    val l = layer(id)
                    val layers = vm.project.layers.toMutableList()
                    val at = layers.indexOf(l)
                    layers.removeAt(at)
                    val target = when (a.optString("to").lowercase()) {
                        "front" -> layers.size
                        "back" -> 0
                        "forward" -> at + 1
                        "backward" -> at - 1
                        else -> error("to: usá front, back, forward o backward")
                    }
                    layers.add(target.coerceIn(0, layers.size), l)
                    vm.replace(vm.project.copy(layers = layers))
                }
                "Orden cambiado"
            }
        },
        Tool("group", "Une capas para moverlas juntas", listOf(Arg("ids", "array", "Ids de capas", true, "integer"))) { a ->
            edit {
                val ids = a.ids("ids").onEach { layer(it) }.toSet()
                val before = vm.project
                vm.mark(ids)
                vm.group()
                vm.mark(null)
                require(vm.project != before) { "Hacen falta al menos dos capas visibles" }
                "Grupo con id ${vm.project.layers.first { it.kind == Kind.GROUP && it.id !in before.layers.map { l -> l.id } }.id}"
            }
        },
        Tool("ungroup", "Separa un grupo", listOf(Arg("id", "integer", "Id del grupo", true))) { a ->
            edit {
                val g = layer(a.getLong("id"), Kind.GROUP)
                vm.mark(null)
                vm.select(g.id)
                vm.ungroup()
                vm.mark(null)
                "Grupo separado"
            }
        },
        Tool("set_ratio", "Cambia el formato reacomodando el tamaño de las capas",
            listOf(Arg("ratio", "string", names(Ratio.entries), true))) { a ->
            edit { require(a.has("ratio")) { "Falta ratio" }; vm.setRatio(a.pick("ratio", vm.project.ratio)); "Formato cambiado" }
        },
        Tool("safe_zones", "Zona que no tapan los botones de TikTok y Reels, y un cuadro con esa zona marcada",
            listOf(Arg("time", "number", "Segundo"))) { a ->
            val (project, at) = onMain {
                projectOpen()
                require(vm.project.clips.isNotEmpty()) { "El proyecto todavía no tiene fotos ni videos" }
                vm.project to a.ms("time", vm.playhead).coerceAtMost(vm.project.durationMs)
            }
            val frame = vm.frame(project, at)
            Canvas(frame).drawRect(frame.width * SAFE_LEFT, frame.height * SAFE_TOP, frame.width * (1 - SAFE_RIGHT),
                frame.height * (1 - SAFE_BOTTOM), Paint().apply { style = Paint.Style.STROKE; strokeWidth = 6f; color = Color.CYAN })
            image(Bitmap.createScaledBitmap(frame, frame.width / 2, frame.height / 2, true))
                .put(JSONObject().put("type", "text").put("text",
                    "Poné textos con x entre $SAFE_LEFT y ${1 - SAFE_RIGHT}, y entre $SAFE_TOP y ${1 - SAFE_BOTTOM}"))
        },
        Tool("add_subtitles", "Subtítulos: automáticos a partir de la voz, o con las palabras y tiempos que mandes",
            listOf(Arg("language", "string", names(Lang.entries) + " (automáticos; la primera vez baja el idioma)"),
                Arg("from", "string", "video (por defecto) o audio"),
                Arg("words", "array", "Manual: objetos {text, start, end} en segundos", false, "object"),
                Arg("template", "string", names(Template.entries)))) { a ->
            edit {
                val words = a.optJSONArray("words")
                if (words == null) {
                    require(vm.working == null) { "Hay otra tarea en curso" }
                    vm.message = null
                    vm.autoSubtitles(a.pick("language", Lang.ES), !a.optString("from").equals("audio", true))
                    require(vm.working != null) { vm.message ?: "No se pudo empezar" }
                    "Reconociendo la voz: consultá get_status y después get_project"
                } else {
                    val list = (0 until words.length()).map { words.getJSONObject(it) }
                        .map { Word(it.getString("text"), it.ms("start", 0), it.ms("end", 0)) }.sortedBy { it.startMs }
                    require(list.isNotEmpty()) { "words está vacío" }
                    val start = list.first().startMs
                    addLayer(Layer(vm.nextId(), Kind.SUBS, start, (list.maxOf { it.endMs } - start + 300).coerceAtLeast(500),
                        words = list.map { it.copy(startMs = it.startMs - start, endMs = maxOf(it.endMs, it.startMs + 50) - start) },
                        y = Prop(0.76f), template = a.pick("template", Template.HIGHLIGHT)))
                }
            }
        },
        Tool("voiceover", "Genera narración con la voz del celular y la agrega como audio",
            listOf(Arg("text", "string", "Lo que tiene que decir", true), Arg("start", "number", "Segundo"),
                Arg("language", "string", "Código como es-AR, en-US o pt-BR"))) { a ->
            onMain { projectOpen(); require(vm.project.clips.isNotEmpty()) { "Primero hace falta una foto o un video" } }
            val file = File(folder.parentFile, "voice").apply { mkdirs() }.resolve("tts_${vm.nextId()}.wav")
            speak(context, a.getString("text").take(2000), java.util.Locale.forLanguageTag(a.optString("language", "es-AR")), file)
            edit {
                val added = addSoundAt(Uri.fromFile(file), a.ms("start", vm.playhead))
                "Voz agregada con id ${added.id}; dura ${secs(added.durMs)} s de ${secs(added.srcMs)} s (si falta, alargá el video)"
            }
        },
        Tool("cut_silences", "Corta los silencios de un video de la pista principal",
            listOf(Arg("id", "integer", "Id del clip", true), Arg("min_silence", "number", "Segundos mínimos para cortar (0.5)"),
                Arg("padding", "number", "Aire que queda alrededor de la voz (0.1)"))) { a ->
            val c = onMain {
                projectOpen()
                vm.project.clips.find { it.id == a.getLong("id") && !it.isImage } ?: error("No existe ese video")
            }
            val end = c.trimMs + (c.durMs * c.speed).toLong()
            val parts = soundRanges(decodeAudio(context, c.uri), a.ms("min_silence", 500).coerceAtLeast(100), a.ms("padding", 100))
                .map { maxOf(it.first, c.trimMs)..minOf(it.last, end) }.filter { it.last - it.first >= 200 }
            require(parts.isNotEmpty()) { "No se encontró sonido en ese clip" }
            edit {
                val clips = parts.mapIndexed { i, r ->
                    c.copy(id = vm.nextId(), trimMs = r.first, durMs = ((r.last - r.first) / c.speed).toLong().coerceAtLeast(100),
                        transition = if (i == 0) c.transition else Transition.NONE)
                }
                require(vm.project.clips.any { it.id == c.id }) { "El clip cambió mientras tanto" }
                vm.replace(vm.project.copy(clips = vm.project.clips.flatMap { if (it.id == c.id) clips else listOf(it) }))
                vm.loadThumbs(clips)
                val removed = c.durMs - clips.sumOf { it.durMs }
                "Quedaron ${clips.size} partes; se quitaron ${secs(removed.coerceAtLeast(0))} s"
            }
        },
        Tool("normalize_audio", "Nivela el volumen de una pista para que se escuche fuerte sin saturar",
            listOf(Arg("id", "integer", "Id de la capa de audio", true))) { a ->
            val l = onMain { layer(a.getLong("id"), Kind.AUDIO) }
            replaceSound(l.id, normalize(decodeAudio(context, l.uri)))
            text("Volumen nivelado")
        },
        Tool("remove_noise", "Reduce el ruido de fondo de una pista de audio", listOf(Arg("id", "integer", "Id de la capa de audio", true))) { a ->
            val l = onMain { layer(a.getLong("id"), Kind.AUDIO) }
            replaceSound(l.id, denoise(decodeAudio(context, l.uri)))
            text("Ruido reducido")
        },
        Tool("duck", "Baja la música mientras se oye la voz",
            listOf(Arg("music", "integer", "Id de la capa de música", true), Arg("voice", "integer", "Id de la capa de voz", true),
                Arg("level", "number", "Volumen de la música con voz, 0 a 1 (0.25)"))) { a ->
            val (music, voice) = onMain { layer(a.getLong("music"), Kind.AUDIO) to layer(a.getLong("voice"), Kind.AUDIO) }
            require(music.id != voice.id) { "music y voice tienen que ser pistas distintas" }
            val spoken = soundRanges(decodeAudio(context, voice.uri), 400, 150)
                .map { maxOf(it.first, voice.trimMs)..minOf(it.last, voice.trimMs + voice.durMs) }.filter { !it.isEmpty() }
                // De tiempo de la voz a tiempo del archivo de música.
                .map { val shift = voice.startMs - voice.trimMs - music.startMs + music.trimMs; (it.first + shift)..(it.last + shift) }
            require(spoken.isNotEmpty()) { "No se encontró voz en esa pista" }
            replaceSound(music.id, duck(decodeAudio(context, music.uri), spoken, a.number("level", 0.25f, 0f..1f)))
            text("La música baja cuando hay voz")
        },
        Tool("speed_ramp", "Rampa de velocidad: parte un video en tramos que aceleran o frenan de a poco",
            listOf(Arg("id", "integer", "Id del clip", true), Arg("from", "number", "Velocidad inicial 0.25 a 4", true),
                Arg("to", "number", "Velocidad final", true), Arg("steps", "integer", "Tramos (6)"))) { a ->
            edit {
                val c = vm.project.clips.find { it.id == a.getLong("id") && !it.isImage } ?: error("No existe ese video")
                require(a.has("from") && a.has("to")) { "Faltan from y to" }
                val first = a.number("from", 1f, 0.25f..4f)
                val last = a.number("to", 1f, 0.25f..4f)
                val span = (c.durMs * c.speed).toLong()
                val n = a.optInt("steps", 6).coerceIn(2, 12).coerceAtMost((span / 200).toInt().coerceAtLeast(1))
                val clips = (0 until n).map { i ->
                    val begin = c.trimMs + span * i / n
                    val speed = first + (last - first) * (i + 0.5f) / n
                    c.copy(id = vm.nextId(), trimMs = begin, speed = speed, transition = if (i == 0) c.transition else Transition.NONE,
                        durMs = ((c.trimMs + span * (i + 1) / n - begin) / speed).toLong().coerceAtLeast(100))
                }
                vm.replace(vm.project.copy(clips = vm.project.clips.flatMap { if (it.id == c.id) clips else listOf(it) }))
                vm.loadThumbs(clips)
                "Rampa en $n tramos: ${clips.joinToString { it.id.toString() }}"
            }
        },
        Tool("list_fonts", "Fuentes importadas") { text(JSONArray(fontsDir(context).listFiles().orEmpty().map { it.nameWithoutExtension }).toString()) },
        Tool("import_font", "Descarga una fuente TTF u OTF desde una dirección https",
            listOf(Arg("url", "string", "Dirección directa al archivo", true), Arg("name", "string", "Nombre", true))) { a ->
            text("Fuente guardada: ${downloadFont(context, a.getString("url"), a.getString("name")).nameWithoutExtension}")
        },
        Tool("save_style", "Guarda color, letra, efecto y animaciones de una capa (si es imagen, también como logo)",
            listOf(Arg("name", "string", "Nombre del estilo", true), Arg("id", "integer", "Capa de la que copiar", true))) { a ->
            edit { styles.save(a.getString("name").take(40), layer(a.getLong("id"))); "Estilo guardado" }
        },
        Tool("list_styles", "Estilos guardados") { text(JSONArray(styles.names()).toString()) },
        Tool("apply_style", "Aplica un estilo a capas; sin ids y si tiene logo, agrega el logo",
            listOf(Arg("name", "string", "Nombre", true), Arg("ids", "array", "Ids de capas", false, "integer"))) { a ->
            edit {
                val style = styles.get(a.getString("name")) ?: error("No existe ese estilo")
                if (!a.has("ids")) {
                    val logo = style.optString("logo")
                    require(logo.isNotEmpty()) { "Ese estilo no tiene logo: mandá ids" }
                    addLayer(Layer(vm.nextId(), Kind.IMAGE, 0, vm.project.durationMs.coerceAtLeast(1000), uri = logo,
                        x = Prop(0.8f), y = Prop(0.12f), scale = Prop(0.6f)))
                } else {
                    a.ids("ids").forEach { id -> layer(id); swap(id) { styles.apply(style, it) } }
                    "Estilo aplicado"
                }
            }
        },
    )

    override fun tools() = JSONArray(all.map { t ->
        JSONObject().put("name", t.name).put("description", t.help).put("inputSchema", JSONObject()
            .put("type", "object")
            .put("properties", JSONObject().also { p ->
                t.args.forEach { arg ->
                    val schema = JSONObject().put("type", arg.type).put("description", arg.help)
                    if (arg.items != null) schema.put("items", JSONObject().put("type", arg.items))
                    p.put(arg.name, schema)
                }
            })
            .put("required", JSONArray(t.args.filter { it.required }.map { it.name })))
    })

    override fun call(name: String, args: JSONObject): JSONArray =
        (all.find { it.name == name } ?: error("No existe la herramienta $name")).run(args)
}

private const val MAX_FRAMES = 24
private const val NO_GALLERY = "La app no tiene permiso para ver la galería: el usuario lo da en IA → Permitir que la IA vea mi galería"
private val NOT_IN_BATCH = setOf("batch", "create_project", "open_project", "undo", "export")

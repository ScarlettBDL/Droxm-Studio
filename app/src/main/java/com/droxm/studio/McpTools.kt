package com.droxm.studio

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/** Las herramientas de la IA. Todo cambio pasa por el ViewModel, así que se puede deshacer. */
class McpTools(private val vm: EditorViewModel, private val folder: File) : McpHandler {

    private class Arg(val name: String, val type: String, val help: String, val required: Boolean = false)

    private class Tool(val name: String, val help: String, val args: List<Arg> = emptyList(), val run: (JSONObject) -> JSONArray)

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
                    .put("motion", c.motion.name).also { at += c.durMs }
            }))
            .put("layers", JSONArray(p.layers.map { l ->
                JSONObject().put("id", l.id).put("kind", l.kind.name).put("start", secs(l.startMs))
                    .put("duration", secs(l.durMs)).put("x", l.x.base.toDouble()).put("y", l.y.base.toDouble())
                    .put("scale", l.scale.base.toDouble()).put("rotation", l.rotation.base.toDouble())
                    .put("alpha", l.alpha.base.toDouble()).put("locked", l.locked).put("hidden", l.hidden).also {
                        if (l.kind == Kind.TEXT) it.put("text", l.text)
                        if (l.kind == Kind.FX) it.put("effect", l.videoFx.name)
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
        animIn = a.pick("anim_in", animIn),
        animOut = a.pick("anim_out", animOut),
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
        Tool("add_text", "Agrega un texto", listOf(Arg("text", "string", "El texto", true)) + timing + look +
            listOf(Arg("font", "string", names(Font.entries)), Arg("style", "string", names(Fx.entries)),
                Arg("anim_in", "string", names(Anim.entries)), Arg("anim_out", "string", names(Anim.entries)))) { a ->
            edit { addLayer(Layer(vm.nextId(), Kind.TEXT, a.start(), 3000, text = a.getString("text").take(500)).with(a)) }
        },
        Tool("add_shape", "Agrega una figura",
            listOf(Arg("shape", "string", "RECT, CIRCLE, TRIANGLE, STAR, HEART o ARROW", true)) + timing + look) { a ->
            edit {
                val kind = a.pick("shape", Kind.RECT)
                require(kind in listOf(Kind.RECT, Kind.CIRCLE, Kind.TRIANGLE, Kind.STAR, Kind.HEART, Kind.ARROW)) { "shape no válida" }
                addLayer(Layer(vm.nextId(), kind, a.start(), 3000, color = 0xFF8B5CF6.toInt()).with(a))
            }
        },
        Tool("add_image", "Superpone una imagen mandada en base64 (PNG o JPG)",
            listOf(Arg("data", "string", "La imagen en base64", true)) + timing + look) { a ->
            val bytes = Base64.decode(a.getString("data").substringAfter("base64,"), Base64.DEFAULT)
            require(BitmapFactory.decodeByteArray(bytes, 0, bytes.size) != null) { "Eso no es una imagen" }
            edit {
                folder.mkdirs()
                val file = File(folder, "ia_${vm.nextId()}.img").apply { writeBytes(bytes) }
                addLayer(Layer(vm.nextId(), Kind.IMAGE, a.start(), 3000, uri = Uri.fromFile(file).toString()).with(a))
            }
        },
        Tool("add_background", "Agrega al final un clip de color liso o degradado",
            listOf(Arg("color", "string", "#RRGGBB", true), Arg("color2", "string", "Segundo color del degradado"))) { a ->
            edit {
                val from = a.color(0)
                val to = if (a.has("color2")) JSONObject().put("color", a.getString("color2")).color(from) else from
                vm.addBackground(from, to)
                "Fondo agregado con id ${vm.project.clips.last().id}"
            }
        },
        Tool("add_effect", "Agrega un efecto de video como capa",
            listOf(Arg("effect", "string", names(VideoFx.entries), true), Arg("amount", "number", "Intensidad de 0.1 a 1")) + timing) { a ->
            edit {
                require(vm.project.clips.isNotEmpty()) { "Primero hace falta una foto o un video" }
                require(a.has("effect")) { "Falta effect" }
                val start = a.start()
                addLayer(Layer(vm.nextId(), Kind.FX, start, a.ms("duration", 2500).coerceAtLeast(100),
                    videoFx = a.pick("effect", VideoFx.SHAKE), amount = a.number("amount", 0.7f, 0.1f..1f)))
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
                Arg("alpha", "number", "Opacidad de 0 a 1"), Arg("volume", "number", "Volumen de 0 a 1")) + timing + look +
                listOf(Arg("font", "string", names(Font.entries)), Arg("style", "string", names(Fx.entries)),
                    Arg("anim_in", "string", names(Anim.entries)), Arg("anim_out", "string", names(Anim.entries)))) { a ->
            edit {
                val id = a.getLong("id")
                val layer = vm.project.layers.find { it.id == id } ?: error("No existe esa capa")
                require(!layer.locked) { "La capa está bloqueada" }
                var new = layer.with(a).copy(volume = a.number("volume", layer.volume, 0f..1f))
                if (a.has("text")) new = new.copy(text = a.getString("text").take(500))
                // El largo no puede pasarse del archivo.
                if (new.kind == Kind.AUDIO || new.kind == Kind.VIDEO) new = new.copy(durMs = minOf(new.durMs, new.srcMs - new.trimMs))
                vm.replace(vm.project.copy(layers = vm.project.layers.map { if (it.id == id) new else it }))
                "Capa actualizada"
            }
        },
        Tool("edit_clip", "Cambia una foto o video de la pista principal",
            listOf(Arg("id", "integer", "Id del clip", true), Arg("duration", "number", "Segundos"),
                Arg("speed", "number", "0.25 a 4, solo video"), Arg("volume", "number", "0 a 1"),
                Arg("filter", "string", names(Filter.entries)), Arg("transition", "string", names(Transition.entries)),
                Arg("motion", "string", names(Motion.entries)), Arg("brightness", "number", "-1 a 1"),
                Arg("contrast", "number", "0.5 a 1.5"), Arg("saturation", "number", "0 a 2"))) { a ->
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
                    saturation = a.number("saturation", c.saturation, 0f..2f))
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
        Tool("export", "Exporta a la galería del celular", listOf(Arg("gif", "boolean", "true para un GIF"))) { a ->
            edit {
                require(vm.project.clips.isNotEmpty()) { "El proyecto está vacío" }
                require(vm.exporting == null) { "Ya se está exportando" }
                vm.message = null
                vm.export(a.optBoolean("gif"))
                "Exportación iniciada: consultá get_status"
            }
        },
        Tool("get_status", "Avance de la exportación y último aviso de la app") {
            text(onMain { JSONObject().put("exporting", vm.exporting ?: JSONObject.NULL).put("message", vm.message ?: JSONObject.NULL).toString() })
        },
    )

    override fun tools() = JSONArray(all.map { t ->
        JSONObject().put("name", t.name).put("description", t.help).put("inputSchema", JSONObject()
            .put("type", "object")
            .put("properties", JSONObject().also { p ->
                t.args.forEach { p.put(it.name, JSONObject().put("type", it.type).put("description", it.help)) }
            })
            .put("required", JSONArray(t.args.filter { it.required }.map { it.name })))
    })

    override fun call(name: String, args: JSONObject): JSONArray =
        (all.find { it.name == name } ?: error("No existe la herramienta $name")).run(args)
}

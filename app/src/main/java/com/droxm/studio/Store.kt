package com.droxm.studio

import android.content.Context
import android.graphics.Bitmap
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

/** Datos del proyecto que no forman parte del historial de deshacer. */
data class Info(
    val id: Long,
    val name: String,
    val created: Long = System.currentTimeMillis(),
    val modified: Long = System.currentTimeMillis(),
    val workMs: Long = 0,
    val hd: Boolean = true,
    val uhd: Boolean = false,
)

data class Entry(val info: Info, val project: Project)

class Store(context: Context) {
    private val dir = File(context.filesDir, "projects").apply { mkdirs() }
    private val old = File(context.filesDir, "project.json")

    init { importOld() }

    private fun file(id: Long) = File(dir, "$id.json")
    fun thumb(id: Long) = File(dir, "$id.jpg")

    /** El proyecto único de la versión anterior pasa a la lista. */
    private fun importOld() {
        if (!old.exists()) return
        runCatching {
            val project = Project.fromJson(old.readText())
            if (project.clips.isNotEmpty() || project.layers.isNotEmpty()) {
                save(Entry(Info(System.currentTimeMillis(), "Mi proyecto"), project))
            }
            old.delete()
        }
    }

    fun list(): List<Entry> = (dir.listFiles() ?: emptyArray())
        .filter { it.name.endsWith(".json") }
        .mapNotNull { load(it) }
        .sortedByDescending { it.info.modified }

    private fun load(f: File): Entry? = runCatching {
        val o = JSONObject(AtomicFile(f).readFully().decodeToString())
        Entry(
            Info(o.getLong("id"), o.getString("name"), o.getLong("created"), o.getLong("modified"),
                o.optLong("work"), o.optBoolean("hd", true), o.optBoolean("uhd")),
            Project.fromJson(o.getString("project")),
        )
    }.getOrNull()

    /** Escritura atómica: si la app se cierra a mitad, queda la versión anterior. */
    @Synchronized
    fun save(e: Entry) {
        val json = JSONObject()
            .put("id", e.info.id).put("name", e.info.name).put("created", e.info.created)
            .put("modified", e.info.modified).put("work", e.info.workMs).put("hd", e.info.hd).put("uhd", e.info.uhd)
            .put("project", e.project.toJson())
            .toString()
        val atomic = AtomicFile(file(e.info.id))
        val out = atomic.startWrite()
        runCatching { out.write(json.toByteArray()) }
            .onSuccess { atomic.finishWrite(out) }
            .onFailure { atomic.failWrite(out) }
    }

    fun saveThumb(id: Long, bitmap: Bitmap) {
        runCatching { thumb(id).outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) } }
    }

    fun delete(id: Long) {
        AtomicFile(file(id)).delete()
        thumb(id).delete()
    }

    fun duplicate(e: Entry) {
        val id = System.currentTimeMillis()
        save(Entry(e.info.copy(id = id, name = "${e.info.name} (copia)", created = id, modified = id, workMs = 0), e.project))
        thumb(e.info.id).takeIf { it.exists() }?.copyTo(thumb(id), overwrite = true)
    }
}

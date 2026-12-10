package com.droxm.studio

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import java.io.File

private const val MIN_MS = 100L

class EditorViewModel(app: Application) : AndroidViewModel(app) {
    val renderer = Renderer(app)
    private val exporter = Exporter(app, renderer)
    private val saveFile = File(app.filesDir, "project.json")

    var project by mutableStateOf(
        runCatching { Project.fromJson(saveFile.readText()) }.getOrDefault(Project()))
        private set
    var playhead by mutableLongStateOf(0L)
    var playing by mutableStateOf(false)
    var selected by mutableStateOf<Long?>(null)
    var exporting by mutableStateOf<Int?>(null)
        private set
    var message by mutableStateOf<String?>(null)
    val thumbs = mutableStateMapOf<String, ImageBitmap>()

    private val history = mutableStateListOf<Project>()
    private var saveJob: Job? = null
    private var progressJob: Job? = null
    private var lastId = System.currentTimeMillis()
    private fun newId() = ++lastId

    val canUndo get() = history.isNotEmpty()
    val selectedClip get() = project.clips.find { it.id == selected }
    val selectedLayer get() = project.layers.find { it.id == selected }

    init { project.clips.forEach { loadThumb(it) } }

    /** Guarda un punto de deshacer. Llamar una vez antes de un gesto continuo. */
    fun snapshot() {
        history.add(project)
        if (history.size > 50) history.removeAt(0)
    }

    private fun set(p: Project) {
        project = p
        playhead = playhead.coerceIn(0, p.durationMs)
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(400)
            withContext(Dispatchers.IO) { saveFile.writeText(p.toJson()) }
        }
    }

    private fun commit(p: Project) { snapshot(); set(p) }

    fun undo() {
        val p = history.removeLastOrNull() ?: return
        playing = false
        set(p)
        p.clips.forEach { loadThumb(it) }
    }

    fun setRatio(r: Ratio) = commit(project.copy(ratio = r))

    private fun keep(uri: Uri) {
        runCatching {
            getApplication<Application>().contentResolver
                .takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private class Meta(val durMs: Long, val w: Int, val h: Int)

    private fun metadata(uri: Uri): Meta {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(getApplication<Application>(), uri)
            fun num(key: Int) = r.extractMetadata(key)?.toLongOrNull() ?: 0L
            var w = num(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt()
            var h = num(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
            val rot = num(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
            if (rot == 90L || rot == 270L) w = h.also { h = w }
            return Meta(num(MediaMetadataRetriever.METADATA_KEY_DURATION), w, h)
        } finally {
            r.release()
        }
    }

    fun addMedia(uris: List<Uri>) = viewModelScope.launch {
        val resolver = getApplication<Application>().contentResolver
        val added = withContext(Dispatchers.IO) {
            uris.mapNotNull { uri ->
                keep(uri)
                runCatching {
                    if (resolver.getType(uri)?.startsWith("image/") == true) {
                        val b = renderer.bitmap(uri.toString())!!
                        Clip(newId(), uri.toString(), true, 600_000, 0, 3000, b.width, b.height)
                    } else {
                        val m = metadata(uri)
                        require(m.durMs >= MIN_MS)
                        Clip(newId(), uri.toString(), false, m.durMs, 0, m.durMs, m.w, m.h)
                    }
                }.getOrNull()
            }
        }
        if (added.size < uris.size) message = "Algunos archivos no se pudieron abrir"
        if (added.isEmpty()) return@launch
        commit(project.copy(clips = project.clips + added))
        added.forEach { loadThumb(it) }
    }

    private fun loadThumb(c: Clip) {
        if (c.uri in thumbs) return
        viewModelScope.launch {
            val bmp: Bitmap? = withContext(Dispatchers.IO) {
                if (c.isImage) renderer.bitmap(c.uri, 160) else runCatching {
                    val r = MediaMetadataRetriever()
                    try {
                        r.setDataSource(getApplication<Application>(), Uri.parse(c.uri))
                        r.getScaledFrameAtTime(c.trimMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 160, 160)
                    } finally {
                        r.release()
                    }
                }.getOrNull()
            }
            bmp?.let { thumbs[c.uri] = it.asImageBitmap() }
        }
    }

    private fun addLayer(l: Layer) {
        commit(project.copy(layers = project.layers + l))
        selected = l.id
    }

    private fun newStart() = if (playhead >= project.durationMs - MIN_MS) 0L else playhead

    fun addText(text: String) = addLayer(Layer(newId(), Kind.TEXT, newStart(), 3000, text = text))
    fun addShape(kind: Kind) = addLayer(Layer(newId(), kind, newStart(), 3000, color = 0xFF8B5CF6.toInt()))

    fun addImage(uri: Uri) {
        keep(uri)
        addLayer(Layer(newId(), Kind.IMAGE, newStart(), 3000, uri = uri.toString()))
    }

    fun addAudio(uri: Uri) {
        keep(uri)
        val dur = runCatching { metadata(uri).durMs }.getOrDefault(0L)
        if (dur < MIN_MS) { message = "No se pudo abrir el audio"; return }
        val start = newStart()
        val left = (project.durationMs - start).coerceAtLeast(MIN_MS)
        addLayer(Layer(newId(), Kind.AUDIO, start, minOf(dur, left), uri = uri.toString(), srcMs = dur))
    }

    /** Cambia la capa elegida sin crear punto de deshacer (ver [snapshot]). */
    fun editLayer(f: (Layer) -> Layer) {
        val id = selected ?: return
        set(project.copy(layers = project.layers.map { if (it.id == id) f(it) else it }))
    }

    fun delete() {
        val id = selected ?: return
        commit(project.copy(
            clips = project.clips.filterNot { it.id == id },
            layers = project.layers.filterNot { it.id == id }))
        selected = null
    }

    fun duplicate() {
        selectedClip?.let { c ->
            val list = project.clips.toMutableList()
            list.add(list.indexOf(c) + 1, c.copy(id = newId()))
            commit(project.copy(clips = list))
        }
        selectedLayer?.let { l -> addLayer(l.copy(id = newId())) }
    }

    fun move(step: Int) {
        val c = selectedClip ?: return
        val list = project.clips.toMutableList()
        val i = list.indexOf(c)
        val j = i + step
        if (j !in list.indices) return
        list[i] = list[j].also { list[j] = c }
        commit(project.copy(clips = list))
    }

    /** Divide la capa elegida o, si no hay, el clip bajo el cursor. */
    fun split() {
        val layer = selectedLayer
        if (layer != null) {
            val at = playhead - layer.startMs
            if (at < MIN_MS || layer.durMs - at < MIN_MS) return
            val a = layer.copy(durMs = at)
            val b = layer.copy(id = newId(), startMs = playhead, durMs = layer.durMs - at, trimMs = layer.trimMs + at,
                x = layer.x.shift(at), y = layer.y.shift(at), scale = layer.scale.shift(at),
                rotation = layer.rotation.shift(at), alpha = layer.alpha.shift(at))
            commit(project.copy(layers = project.layers.flatMap { if (it.id == layer.id) listOf(a, b) else listOf(it) }))
            return
        }
        val i = project.clipIndexAt(playhead)
        if (i < 0) return
        val c = project.clips[i]
        val at = playhead - project.clipStart(i)
        if (at < MIN_MS || c.durMs - at < MIN_MS) return
        val a = c.copy(durMs = at)
        val b = c.copy(id = newId(), trimMs = if (c.isImage) 0 else c.trimMs + at, durMs = c.durMs - at)
        val list = project.clips.toMutableList()
        list[i] = a
        list.add(i + 1, b)
        commit(project.copy(clips = list))
    }

    private fun Prop.shift(by: Long) = copy(keys = keys.map { Key(it.t - by, it.v) })

    /** Recorta el inicio o el final de lo elegido hasta el cursor. */
    fun trim(start: Boolean) {
        selectedLayer?.let { l ->
            val at = playhead - l.startMs
            if (start) {
                if (l.durMs - at < MIN_MS) return
                if (at !in 0 until l.durMs) return
                snapshot()
                editLayer {
                    it.copy(startMs = playhead, durMs = it.durMs - at, trimMs = it.trimMs + at,
                        x = it.x.shift(at), y = it.y.shift(at), scale = it.scale.shift(at),
                        rotation = it.rotation.shift(at), alpha = it.alpha.shift(at))
                }
            } else {
                val max = if (l.kind == Kind.AUDIO) l.srcMs - l.trimMs else Long.MAX_VALUE
                if (at < MIN_MS) return
                snapshot()
                editLayer { it.copy(durMs = at.coerceAtMost(max)) }
            }
            return
        }
        val c = selectedClip ?: return
        val i = project.clips.indexOf(c)
        val begin = project.clipStart(i)
        val at = playhead - begin
        if (at < MIN_MS || at > c.durMs - MIN_MS) return
        val new = if (start) c.copy(trimMs = if (c.isImage) 0 else c.trimMs + at, durMs = c.durMs - at)
        else c.copy(durMs = at)
        commit(project.copy(clips = project.clips.map { if (it.id == c.id) new else it }))
        if (start) playhead = begin
    }

    fun moveLayerHere() {
        snapshot()
        editLayer { it.copy(startMs = playhead) }
    }

    fun export() {
        if (project.clips.isEmpty() || exporting != null) return
        playing = false
        exporting = 0
        exporter.start(project) { error ->
            progressJob?.cancel()
            exporting = null
            message = error ?: "Guardado en Movies/DroxmStudio"
        }
        if (exporting == null) return
        progressJob = viewModelScope.launch {
            while (isActive) { exporting = exporter.progress(); delay(300) }
        }
    }

    fun cancelExport() {
        progressJob?.cancel()
        exporter.cancel()
        exporting = null
    }

    override fun onCleared() = exporter.cancel()
}

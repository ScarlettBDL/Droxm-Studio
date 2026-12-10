package com.droxm.studio

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.SystemClock
import androidx.compose.ui.graphics.asAndroidBitmap
import android.net.Uri
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*

private const val MIN_MS = 100L

class EditorViewModel(app: Application) : AndroidViewModel(app) {
    val renderer = Renderer(app)
    private val exporter = Exporter(app, renderer)
    private val store = Store(app)

    var projects by mutableStateOf(store.list())
        private set
    /** Proyecto abierto; null en la pantalla de inicio. */
    var info by mutableStateOf<Info?>(null)
        private set
    var project by mutableStateOf(Project())
        private set
    var playhead by mutableLongStateOf(0L)
    var playing by mutableStateOf(false)
    /** Punto donde se frena sola la reproducción, para mostrar una animación. */
    var stopAt: Long? = null
    var selected by mutableStateOf<Long?>(null)
        private set
    var exporting by mutableStateOf<Int?>(null)
        private set
    var message by mutableStateOf<String?>(null)
    val thumbs = mutableStateMapOf<String, ImageBitmap>()

    private val history = mutableStateListOf<Project>()
    private val future = mutableStateListOf<Project>()
    private var saveJob: Job? = null
    private var progressJob: Job? = null
    private var dirty = false
    private var lastId = System.currentTimeMillis()
    private fun newId() = ++lastId

    // Tiempo dedicado: cuenta con la app visible y algún toque en los últimos 2 minutos.
    private var resumed = false
    private var lastTouch = SystemClock.elapsedRealtime()

    val canUndo get() = history.isNotEmpty()
    val canRedo get() = future.isNotEmpty()
    val selectedClip get() = project.clips.find { it.id == selected }
    val selectedLayer get() = project.layers.find { it.id == selected }
    /** Tiempo del cursor dentro de la capa elegida. */
    val localTime get() = selectedLayer?.let { (playhead - it.startMs).coerceIn(0, it.durMs) } ?: 0

    init {
        viewModelScope.launch {
            while (isActive) {
                delay(1000)
                val i = info ?: continue
                if (resumed && SystemClock.elapsedRealtime() - lastTouch < 120_000) {
                    info = i.copy(workMs = i.workMs + 1000)
                }
            }
        }
    }

    fun touched() { lastTouch = SystemClock.elapsedRealtime() }
    fun resume() { resumed = true; touched() }
    fun pause() { resumed = false; playing = false; flush() }

    fun thumbFile(id: Long) = store.thumb(id)

    fun create(name: String, ratio: Ratio, hd: Boolean) {
        val now = System.currentTimeMillis()
        val e = Entry(Info(now, name, now, now, hd = hd), Project(ratio = ratio))
        store.save(e)
        projects = store.list()
        open(now)
    }

    fun open(id: Long) {
        val e = projects.find { it.info.id == id } ?: return
        history.clear(); future.clear(); thumbs.clear()
        playhead = 0; playing = false; selected = null; stopAt = null; dirty = false
        project = e.project
        info = e.info
        touched()
        project.clips.forEach { loadThumb(it) }
    }

    fun close() {
        playing = false
        flush()
        info = null
        selected = null
        projects = store.list()
    }

    fun rename(e: Entry, name: String) {
        store.save(e.copy(info = e.info.copy(name = name)))
        projects = store.list()
    }

    fun duplicateProject(e: Entry) { store.duplicate(e); projects = store.list() }
    fun deleteProject(e: Entry) { store.delete(e.info.id); projects = store.list() }

    /** Guarda ya, sin esperar el autoguardado. */
    private fun flush() {
        saveJob?.cancel()
        var i = info ?: return
        if (dirty) i = i.copy(modified = System.currentTimeMillis())
        info = i
        dirty = false
        store.save(Entry(i, project))
        val first = project.clips.firstOrNull()?.let { thumbs[it.uri] }
        if (first != null) store.saveThumb(i.id, first.asAndroidBitmap()) else store.thumb(i.id).delete()
    }

    /** Guarda un punto de deshacer. Llamar una vez antes de un gesto continuo. */
    fun snapshot() {
        history.add(project)
        future.clear()
        if (history.size > 50) history.removeAt(0)
    }

    private fun set(p: Project) {
        project = p
        playhead = playhead.coerceIn(0, p.durationMs)
        dirty = true
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(600)
            val i = info ?: return@launch
            withContext(Dispatchers.IO) { store.save(Entry(i.copy(modified = System.currentTimeMillis()), p)) }
        }
    }

    private fun commit(p: Project) { snapshot(); set(p) }

    private fun restore(p: Project) {
        playing = false
        set(p)
        if (selectedClip == null && selectedLayer == null) selected = null
        p.clips.forEach { loadThumb(it) }
    }

    fun undo() {
        val p = history.removeLastOrNull() ?: return
        future.add(project)
        restore(p)
    }

    fun redo() {
        val p = future.removeLastOrNull() ?: return
        history.add(project)
        restore(p)
    }

    fun setRatio(r: Ratio) = commit(project.copy(ratio = r))

    fun setQuality(hd: Boolean) {
        info = info?.copy(hd = hd)
        dirty = true
    }

    /** Elige una capa o clip. Si la capa no está en pantalla, lleva el cursor hasta ella. */
    fun select(id: Long?) {
        selected = id
        val l = selectedLayer ?: return
        if (playhead < l.startMs || playhead >= l.endMs) {
            playhead = (l.startMs + minOf(600, l.durMs / 2)).coerceIn(0, project.durationMs)
        }
    }

    fun seek(ms: Long) {
        playing = false
        stopAt = null
        playhead = ms.coerceIn(0, project.durationMs)
    }

    fun togglePlay() {
        if (project.clips.isEmpty()) return
        stopAt = null
        playing = !playing
    }

    private fun playRange(from: Long, to: Long) {
        if (project.clips.isEmpty()) { message = "Agregá un video o una foto para ver la animación"; return }
        playing = false
        playhead = from.coerceIn(0, project.durationMs)
        stopAt = to.coerceAtMost(project.durationMs)
        viewModelScope.launch { delay(50); playing = true }
    }

    /** Pone la animación y la reproduce para que se vea. */
    fun setAnim(anim: Anim, entry: Boolean) {
        val l = selectedLayer ?: return
        snapshot()
        editLayer { if (entry) it.copy(animIn = anim) else it.copy(animOut = anim) }
        if (anim == Anim.NONE) return
        if (entry) playRange(l.startMs, l.startMs + 900)
        else playRange(l.endMs - 900, l.endMs - 1)
    }

    fun playLayer() {
        val l = selectedLayer ?: return
        playRange(l.startMs, l.endMs - 1)
    }

    private fun keep(uri: Uri) {
        runCatching {
            getApplication<Application>().contentResolver
                .takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private class Meta(val durMs: Long, val w: Int, val h: Int, val hasAudio: Boolean)

    private fun metadata(uri: Uri): Meta {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(getApplication<Application>(), uri)
            fun num(key: Int) = r.extractMetadata(key)?.toLongOrNull() ?: 0L
            var w = num(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt()
            var h = num(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
            val rot = num(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
            if (rot == 90L || rot == 270L) w = h.also { h = w }
            return Meta(num(MediaMetadataRetriever.METADATA_KEY_DURATION), w, h,
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null)
        } finally {
            r.release()
        }
    }

    fun addMedia(uris: List<Uri>) = viewModelScope.launch {
        val resolver = getApplication<Application>().contentResolver
        val target = info?.id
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
        // Si se cambió de proyecto mientras cargaba, no se agrega al que no era.
        if (info?.id != target) return@launch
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
        select(l.id)
    }

    private fun newStart() = if (playhead >= project.durationMs - MIN_MS) 0L else playhead

    fun addText(text: String) = addLayer(Layer(newId(), Kind.TEXT, newStart(), 3000, text = text))
    fun addShape(kind: Kind) = addLayer(Layer(newId(), kind, newStart(), 3000, color = 0xFF8B5CF6.toInt()))

    fun addImage(uri: Uri) {
        keep(uri)
        if (renderer.bitmap(uri.toString()) == null) { message = "No se pudo abrir la imagen"; return }
        addLayer(Layer(newId(), Kind.IMAGE, newStart(), 3000, uri = uri.toString()))
    }

    fun addAudio(uri: Uri) {
        keep(uri)
        val meta = runCatching { metadata(uri) }.getOrNull()
        val dur = meta?.durMs ?: 0
        if (dur < MIN_MS || meta?.hasAudio != true) { message = "Ese archivo no tiene audio"; return }
        val start = newStart()
        val left = (project.durationMs - start).coerceAtLeast(MIN_MS)
        addLayer(Layer(newId(), Kind.AUDIO, start, minOf(dur, left), uri = uri.toString(), srcMs = dur))
    }

    /** Cambia la capa elegida sin crear punto de deshacer (ver [snapshot]). */
    fun editLayer(f: (Layer) -> Layer) {
        val id = selected ?: return
        set(project.copy(layers = project.layers.map { if (it.id == id) f(it) else it }))
    }

    /** Arrastre de un borde en la línea de tiempo. No crea punto de deshacer (ver [snapshot]). */
    fun resize(left: Boolean, delta: Long) {
        selectedClip?.let { c ->
            val maxDur = if (c.isImage) c.srcMs else ((c.srcMs - c.trimMs) / c.speed).toLong()
            if (left) {
                val lowest = if (c.isImage) c.durMs - c.srcMs else -(c.trimMs / c.speed).toLong()
                val d = delta.coerceIn(minOf(lowest, 0), maxOf(c.durMs - MIN_MS, 0))
                editClip { it.copy(trimMs = if (it.isImage) 0 else it.sourceMs(d).coerceAtLeast(0), durMs = it.durMs - d) }
            } else {
                editClip { it.copy(durMs = (it.durMs + delta).coerceIn(MIN_MS, maxOf(maxDur, MIN_MS))) }
            }
        }
        selectedLayer?.let { l ->
            if (left) {
                var lowest = -l.startMs
                if (l.kind == Kind.AUDIO) lowest = maxOf(lowest, -l.trimMs)
                val d = delta.coerceIn(minOf(lowest, 0), maxOf(l.durMs - MIN_MS, 0))
                editLayer {
                    it.copy(startMs = it.startMs + d, durMs = it.durMs - d, trimMs = (it.trimMs + d).coerceAtLeast(0))
                        .mapProps { p -> p.shift(d) }
                }
            } else {
                val max = if (l.kind == Kind.AUDIO) l.srcMs - l.trimMs else 600_000L
                editLayer { it.copy(durMs = (it.durMs + delta).coerceIn(MIN_MS, maxOf(max, MIN_MS))) }
            }
        }
    }

    fun editClip(f: (Clip) -> Clip) {
        val id = selected ?: return
        set(project.copy(clips = project.clips.map { if (it.id == id) f(it) else it }))
    }

    fun setSpeed(speed: Float) {
        val c = selectedClip ?: return
        if (c.isImage || c.speed == speed) return
        snapshot()
        editClip { it.copy(speed = speed, durMs = (it.durMs * it.speed / speed).toLong().coerceAtLeast(MIN_MS)) }
    }

    /** Pasa el filtro y los ajustes del clip elegido a todos. */
    fun colorToAll() {
        val c = selectedClip ?: return
        commit(project.copy(clips = project.clips.map {
            it.copy(filter = c.filter, bright = c.bright, contrast = c.contrast, saturation = c.saturation)
        }))
    }

    /** Convierte el sonido del video en una pista aparte y silencia el clip. */
    fun extractAudio() {
        val c = selectedClip ?: return
        if (c.isImage || c.speed != 1f) { message = "Solo funciona con videos a velocidad 1x"; return }
        if (runCatching { metadata(Uri.parse(c.uri)).hasAudio }.getOrDefault(false).not()) {
            message = "Este video no tiene sonido"
            return
        }
        val start = project.clipStart(project.clips.indexOf(c))
        val audio = Layer(newId(), Kind.AUDIO, start, c.durMs, uri = c.uri, trimMs = c.trimMs, srcMs = c.srcMs)
        commit(project.copy(
            clips = project.clips.map { if (it.id == c.id) it.copy(volume = 0f) else it },
            layers = project.layers + audio))
        select(audio.id)
    }

    /** Mueve, escala o gira. En capas animadas escribe un keyframe en el cursor. */
    fun transform(dx: Float, dy: Float, zoom: Float, turn: Float) = editLayer {
        val t = playhead - it.startMs
        it.copy(
            x = it.x.with(t, it.x.at(t) + dx),
            y = it.y.with(t, it.y.at(t) + dy),
            scale = it.scale.with(t, (it.scale.at(t) * zoom).coerceIn(0.1f, 8f)),
            rotation = it.rotation.with(t, it.rotation.at(t) + turn),
        )
    }

    fun toggleKey() {
        val l = selectedLayer ?: return
        val t = localTime
        if (t < 0 || t > l.durMs) { message = "Poné el cursor sobre la capa"; return }
        playing = false
        snapshot()
        editLayer { layer ->
            if (layer.hasKey(t)) layer.mapProps { it.removeKey(t) } else layer.mapProps { it.addKey(t) }
        }
    }

    fun setEase(e: Ease) {
        val t = localTime
        snapshot()
        editLayer { layer -> layer.mapProps { it.ease(t, e) } }
    }

    fun jumpKey(step: Int) {
        val l = selectedLayer ?: return
        val times = l.keyTimes.map { it + l.startMs }
        val next = if (step > 0) times.firstOrNull { it > playhead + KEY_SNAP_MS }
        else times.lastOrNull { it < playhead - KEY_SNAP_MS }
        next?.let { playing = false; playhead = it.coerceIn(0, project.durationMs) }
    }

    /** Sube o baja la capa en el orden de dibujo. */
    fun raise(step: Int) {
        val l = selectedLayer ?: return
        val list = project.layers.toMutableList()
        val i = list.indexOf(l)
        val j = i + step
        if (j !in list.indices) return
        list[i] = list[j].also { list[j] = l }
        commit(project.copy(layers = list))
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
            val b = layer.copy(id = newId(), startMs = playhead, durMs = layer.durMs - at, trimMs = layer.trimMs + at)
                .mapProps { it.shift(at) }
            commit(project.copy(layers = project.layers.flatMap { if (it.id == layer.id) listOf(a, b) else listOf(it) }))
            return
        }
        val i = project.clipIndexAt(playhead)
        if (i < 0) return
        val c = project.clips[i]
        val at = playhead - project.clipStart(i)
        if (at < MIN_MS || c.durMs - at < MIN_MS) return
        val a = c.copy(durMs = at)
        val b = c.copy(id = newId(), trimMs = if (c.isImage) 0 else c.sourceMs(at), durMs = c.durMs - at)
        val list = project.clips.toMutableList()
        list[i] = a
        list.add(i + 1, b)
        commit(project.copy(clips = list))
    }

    /** Recorta el inicio o el final de lo elegido hasta el cursor. */
    fun trim(start: Boolean) {
        selectedLayer?.let { l ->
            val at = playhead - l.startMs
            if (start) {
                if (l.durMs - at < MIN_MS) return
                if (at !in 0 until l.durMs) return
                snapshot()
                editLayer {
                    it.copy(startMs = playhead, durMs = it.durMs - at, trimMs = it.trimMs + at)
                        .mapProps { p -> p.shift(at) }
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
        val new = if (start) c.copy(trimMs = if (c.isImage) 0 else c.sourceMs(at), durMs = c.durMs - at)
        else c.copy(durMs = at)
        commit(project.copy(clips = project.clips.map { if (it.id == c.id) new else it }))
        if (start) playhead = begin
    }

    fun moveLayerHere() {
        snapshot()
        editLayer { it.copy(startMs = playhead) }
    }

    fun export() {
        val hd = info?.hd ?: true
        if (project.clips.isEmpty() || exporting != null) return
        playing = false
        exporting = 0
        exporter.start(project, hd) { error ->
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

    override fun onCleared() {
        flush()
        exporter.cancel()
    }
}

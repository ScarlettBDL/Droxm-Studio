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

/** Capas cuyo largo está limitado por un archivo. */
private val Kind.fromFile get() = this == Kind.AUDIO || this == Kind.VIDEO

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
    /** Capas marcadas en modo de selección múltiple; null cuando está apagado. */
    var multi by mutableStateOf<Set<Long>?>(null)
    var guides by mutableStateOf(false)
    /** Panel abierto en la barra de abajo. */
    var panel by mutableStateOf<String?>(null)
    var magnet by mutableStateOf(true)
    /** Grabación de voz en curso. */
    var recording by mutableStateOf(false)
        private set
    private var recorder: android.media.MediaRecorder? = null
    private var recordFile: java.io.File? = null
    private var recordStart = 0L
    var copiedStyle by mutableStateOf<Layer?>(null)
        private set
    /** Dibujo en curso. */
    var draft by mutableStateOf<Draft?>(null)
    /** Texto de la tarea larga en curso (subtítulos). */
    var working by mutableStateOf<String?>(null)
        private set
    var message by mutableStateOf<String?>(null)
    val thumbs = mutableStateMapOf<String, ImageBitmap>()

    private val history = mutableStateListOf<Project>()
    private val future = mutableStateListOf<Project>()
    private var saveJob: Job? = null
    private var progressJob: Job? = null
    private var dirty = false
    private var lastId = System.currentTimeMillis()
    @Synchronized private fun newId() = ++lastId

    // Tiempo dedicado: cuenta con la app visible y algún toque en los últimos 2 minutos.
    private var resumed = false
    private var lastTouch = SystemClock.elapsedRealtime()

    val canUndo get() = history.isNotEmpty()
    val canRedo get() = future.isNotEmpty()
    val selectedClip get() = project.clips.find { it.id == selected }
    val selectedLayer get() = project.layers.find { it.id == selected }
    /** Capas a las que se aplican los cambios: las marcadas o la elegida. */
    val targets: List<Layer>
        get() {
            val ids = multi ?: setOfNotNull(selected)
            return project.layers.filter { it.id in ids }
        }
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
    fun pause() { stopRecording(); resumed = false; playing = false; flush() }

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
        multi = null; draft = null; panel = null
        project = e.project
        info = e.info
        touched()
        project.clips.forEach { loadThumb(it) }
    }

    fun close() {
        stopRecording()
        playing = false
        flush()
        cancelWork()
        panel = null
        info = null
        selected = null
        multi = null
        draft = null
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

    private var batching = false

    /** Todo lo que se cambie hasta [endBatch] se deshace de una sola vez. */
    fun beginBatch() {
        snapshot()
        batching = true
    }

    /** Con [keep] en false se vuelve a como estaba antes del lote. */
    fun endBatch(keep: Boolean) {
        batching = false
        if (!keep) { undo(); future.removeLastOrNull() }
    }

    /** Marca varias capas (o ninguna) para unirlas. */
    fun mark(ids: Set<Long>?) {
        multi = ids
        selected = null
        panel = null
    }

    /** Guarda un punto de deshacer. Llamar una vez antes de un gesto continuo. */
    fun snapshot() {
        if (batching) return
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
        multi = multi?.filter { id -> p.layers.any { it.id == id } }?.toSet()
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

    /** Cambia el formato y achica o agranda las capas para que ocupen lo mismo. */
    fun setRatio(r: Ratio) {
        fun fit(x: Ratio) = minOf(1f, x.h.toFloat() / x.w)
        val k = fit(r) / fit(project.ratio)
        fun Prop.times() = copy(base = base * k, keys = keys.map { it.copy(v = it.v * k) })
        commit(project.copy(ratio = r, layers = project.layers.map {
            if (it.kind == Kind.AUDIO || it.kind == Kind.FX || it.kind == Kind.CAMERA) it else it.copy(scale = it.scale.times())
        }))
    }

    fun importFont(uri: Uri) {
        runCatching {
            val bytes = getApplication<Application>().contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            val name = uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.') ?: "fuente"
            val file = saveFont(getApplication(), name, bytes)
            apply { it.copy(fontUri = file.absolutePath) }
        }.onFailure { message = it.message ?: "No se pudo importar la fuente" }
    }

    /** Arma el clip de un archivo de la galería. Se puede llamar fuera del hilo de la pantalla. */
    fun clipFor(uri: Uri, isImage: Boolean): Clip {
        if (isImage) {
            val b = renderer.bitmap(uri.toString()) ?: error("No se pudo abrir la imagen")
            return Clip(newId(), uri.toString(), true, 600_000, 0, 3000, b.width, b.height)
        }
        val m = metadata(uri)
        require(m.durMs >= MIN_MS) { "No se pudo abrir el video" }
        return Clip(newId(), uri.toString(), false, m.durMs, 0, m.durMs, m.w, m.h)
    }

    /** Largo en ms y si tiene sonido. */
    fun probe(uri: Uri): Pair<Long, Boolean> = metadata(uri).let { it.durMs to it.hasAudio }

    fun loadThumbs(clips: List<Clip>) = clips.forEach { loadThumb(it) }

    fun addClips(clips: List<Clip>) {
        commit(project.copy(clips = project.clips + clips))
        clips.forEach { loadThumb(it) }
    }

    fun setQuality(hd: Boolean, uhd: Boolean = false) {
        info = info?.copy(hd = hd, uhd = uhd)
        dirty = true
    }

    fun startMulti() {
        panel = null
        multi = selectedLayer?.let { setOf(it.id) } ?: emptySet()
        selected = null
        playing = false
    }

    fun endMulti() { multi = null; panel = null }

    fun selectAll() { multi = project.layers.map { it.id }.toSet() }

    /** Elige una capa o clip. Si la capa no está en pantalla, lleva el cursor hasta ella. */
    fun select(id: Long?) {
        val marked = multi
        if (marked != null) {
            if (id != null && project.layers.any { it.id == id }) multi = if (id in marked) marked - id else marked + id
            return
        }
        if (selected != id) panel = null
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

    // --- IA (MCP): apagado al abrir la app; la clave queda guardada ---

    private val prefs = app.getSharedPreferences("mcp", 0)
    var mcpToken by mutableStateOf(prefs.getString("token", null) ?: newToken())
        private set
    private var server: McpServer? = null
    var mcpOn by mutableStateOf(false)
        private set
    var mcpLan by mutableStateOf(false)
        private set

    private fun newToken(): String {
        val bytes = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }.also { prefs.edit().putString("token", it).apply() }
    }

    private val tunnel = Tunnel(app)
    /** Dirección pública mientras el túnel está abierto; vacía mientras conecta, null si está apagado. */
    var tunnelUrl by mutableStateOf<String?>(null)
        private set

    /** Si la dirección ya existe en internet: null mientras se averigua. Solo se comprueba la rápida. */
    var tunnelReady by mutableStateOf<Boolean?>(null)
        private set
    private var tunnelCheck: Job? = null

    private fun checkTunnel(url: String) {
        tunnelCheck?.cancel()
        tunnelReady = null
        if (tunnelMode != TunnelMode.QUICK) { tunnelReady = true; return }
        val host = url.removePrefix("https://")
        tunnelCheck = viewModelScope.launch {
            // Preguntar muy pronto deja guardado "no existe" durante un buen rato.
            delay(20_000)
            repeat(20) { attempt ->
                if (attempt == 4) tunnelReady = false
                val found = withContext(Dispatchers.IO) {
                    runCatching {
                        val c = java.net.URL("https://dns.google/resolve?type=A&name=$host").openConnection()
                        c.connectTimeout = 8000
                        c.readTimeout = 8000
                        org.json.JSONObject(c.getInputStream().bufferedReader().readText()).has("Answer")
                    }.getOrDefault(false)
                }
                if (found) { tunnelReady = true; return@launch }
                delay(20_000)
            }
        }
    }

    /** Dirección fija: el modo elegido y los datos de la cuenta de cada uno, guardados en el celular. */
    var tunnelMode by mutableStateOf(TunnelMode.entries.find { it.name == prefs.getString("mode", null) } ?: TunnelMode.QUICK)
        private set
    var tunnelKey by mutableStateOf(prefs.getString("key_${tunnelMode.name}", "")!!)
        private set
    var tunnelHost by mutableStateOf(prefs.getString("host_${tunnelMode.name}", "")!!)
        private set

    fun chooseTunnelMode(mode: TunnelMode) {
        setTunnel(false)
        tunnelMode = mode
        tunnelKey = prefs.getString("key_${mode.name}", "")!!
        tunnelHost = prefs.getString("host_${mode.name}", "")!!
        prefs.edit().putString("mode", mode.name).apply()
    }

    fun setTunnelAccount(key: String, host: String) {
        tunnelKey = key.trim()
        tunnelHost = host.trim().removePrefix("https://").trimEnd('/')
        prefs.edit().putString("key_${tunnelMode.name}", tunnelKey).putString("host_${tunnelMode.name}", tunnelHost).apply()
    }

    fun setTunnel(on: Boolean) {
        if (!on) {
            tunnel.stop()
            tunnelCheck?.cancel()
            tunnelUrl = null
            return
        }
        if (!mcpOn) setMcp(true)
        if (!mcpOn) return
        tunnelUrl = ""
        runCatching {
            tunnel.start(8765,
                onUrl = { url -> viewModelScope.launch { if (tunnelUrl != null) { tunnelUrl = url; checkTunnel(url) } } },
                onEnd = { why -> viewModelScope.launch { tunnelUrl = null; message = "Se cortó el túnel: $why" } },
                mode = tunnelMode, token = tunnelKey, host = tunnelHost)
        }.onFailure { tunnelUrl = null; tunnel.stop(); message = it.message ?: "No se pudo abrir el túnel" }
    }

    fun setMcp(on: Boolean, lan: Boolean = mcpLan) {
        if (!on) setTunnel(false)
        server?.stop()
        server = null
        mcpOn = false
        mcpLan = lan
        if (!on) return
        runCatching {
            server = McpServer(mcpToken, McpTools(this, java.io.File(getApplication<Application>().filesDir, "frames")), lan)
            mcpOn = true
        }.onFailure { message = "No se pudo abrir el servidor: ${it.message}" }
    }

    fun renewMcpToken() {
        mcpToken = newToken()
        if (mcpOn) setMcp(true)
    }

    /** Cambia el proyecto entero, con deshacer. */
    fun replace(p: Project) = commit(p)

    fun nextId() = newId()

    /** El cuadro en [t] tal como sale: video o foto con su color y encuadre, más capas y transiciones. */
    fun frame(p: Project, t: Long): Bitmap {
        val i = p.clipIndexAt(t.coerceAtMost(p.durationMs - 1))
        val c = p.clips[i]
        val begin = p.clipStart(i)
        val base = frameAt(c, t - begin) ?: error("No se pudo leer el cuadro")
        val out = Bitmap.createBitmap(p.ratio.w, p.ratio.h, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        canvas.drawColor(android.graphics.Color.BLACK)
        val width = out.width.toFloat()
        val height = out.height.toFloat()
        val odd = c.turn % 2 == 1
        val k = if (odd) minOf(width / base.height, height / base.width) else minOf(width / base.width, height / base.height)
        val w = base.width * k
        val h = base.height * k
        val g = p.geomAt(t)
        val (zoom, shift) = c.motion.at(((t - begin) / c.durMs.toFloat()).coerceIn(0f, 1f))
        val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
        p.colorAt(c, t)?.let { paint.colorFilter = android.graphics.ColorMatrixColorFilter(it) }
        val tilt = p.tiltAt(c, t)
        canvas.save()
        canvas.translate(width / 2, height / 2)
        if (!tilt.flat || tilt.scale != 1f) {
            canvas.concat(tiltMatrix(tilt, width))
            canvas.scale(tilt.scale, tilt.scale)
            canvas.clipRect(-width / 2, -height / 2, width / 2, height / 2)
        }
        canvas.translate(g.dx * width, g.dy * height)
        canvas.rotate(g.turn)
        canvas.scale(g.scale, g.scale)
        canvas.translate(c.panX * width, c.panY * height)
        canvas.rotate(c.angle)
        canvas.scale(c.zoom, c.zoom)
        canvas.translate(shift * width / 2, 0f)
        canvas.scale(zoom * if (c.mirror) -1f else 1f, zoom)
        canvas.rotate(c.turn * 90f)
        canvas.drawBitmap(base, null, android.graphics.RectF(-w / 2, -h / 2, w / 2, h / 2), paint)
        canvas.restore()
        renderer.draw(canvas, width, height, t, p)
        return out
    }

    /** Resultado de la última exportación, para informarlo a la IA. */
    var lastExport: ExportState? = null
        private set

    /** Pone la animación y la reproduce para que se vea. */
    fun setAnim(anim: Anim, entry: Boolean) {
        val first = targets.minByOrNull { it.startMs } ?: return
        snapshot()
        editLayer { if (entry) it.copy(animIn = anim) else it.copy(animOut = anim) }
        if (anim == Anim.NONE) return
        if (entry) playRange(first.startMs, first.startMs + 900)
        else playRange(first.endMs - 900, first.endMs - 1)
    }

    fun playLayer() {
        val l = targets.firstOrNull() ?: return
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

    fun addAudio(uri: Uri, at: Long? = null) {
        keep(uri)
        val meta = runCatching { metadata(uri) }.getOrNull()
        val dur = meta?.durMs ?: 0
        if (dur < MIN_MS || meta?.hasAudio != true) { message = "Ese archivo no tiene audio"; return }
        val start = at ?: newStart()
        val left = (project.durationMs - start).coerceAtLeast(MIN_MS)
        addLayer(Layer(newId(), Kind.AUDIO, start, minOf(dur, left), uri = uri.toString(), srcMs = dur))
    }

    /** Cambia las capas elegidas sin crear punto de deshacer (ver [snapshot]). */
    fun editLayer(f: (Layer) -> Layer) {
        val ids = multi ?: setOfNotNull(selected)
        if (ids.isEmpty()) return
        set(project.copy(layers = project.layers.map { if (it.id in ids && !it.locked) f(it) else it }))
    }

    /** Un cambio suelto (un toque) sobre las capas elegidas, con deshacer. */
    fun apply(f: (Layer) -> Layer) {
        if (targets.isEmpty()) return
        snapshot()
        editLayer(f)
    }

    /** Arrastre de un borde en la línea de tiempo. No crea punto de deshacer (ver [snapshot]). */
    fun resize(left: Boolean, delta: Long) {
        if (selectedLayer?.locked == true) return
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
                if (l.kind.fromFile) lowest = maxOf(lowest, -l.trimMs)
                val d = delta.coerceIn(minOf(lowest, 0), maxOf(l.durMs - MIN_MS, 0))
                editLayer {
                    it.copy(startMs = it.startMs + d, durMs = it.durMs - d, trimMs = (it.trimMs + d).coerceAtLeast(0))
                        .mapProps { p -> p.shift(d) }
                }
            } else {
                val max = if (l.kind.fromFile) l.srcMs - l.trimMs else 600_000L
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
        // Con la cámara se arrastra la escena: ella va para el otro lado.
        val k = if (it.kind == Kind.CAMERA) -1f / it.scale.at(t).coerceAtLeast(0.1f) else 1f
        it.copy(
            x = it.x.with(t, it.x.at(t) + dx * k),
            y = it.y.with(t, it.y.at(t) + dy * k),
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

    fun setEase(e: Ease, bezier: Bezier? = null) {
        val t = localTime
        snapshot()
        editLayer { layer -> layer.mapProps { it.ease(t, e, bezier) } }
    }

    /** Mueve la curva propia mientras se arrastra (el punto de deshacer se crea antes). */
    fun dragCurve(bezier: Bezier) {
        val t = localTime
        editLayer { layer -> layer.mapProps { it.ease(t, Ease.CUSTOM, bezier) } }
    }

    fun removeKeyAt(local: Long) {
        snapshot()
        editLayer { layer -> layer.mapProps { it.removeKey(local) } }
    }

    fun removeAllKeys() {
        val l = selectedLayer ?: return
        val t = localTime
        snapshot()
        editLayer {
            // La capa se queda como se ve ahora.
            it.copy(x = Prop(l.x.at(t)), y = Prop(l.y.at(t)), scale = Prop(l.scale.at(t)),
                rotation = Prop(l.rotation.at(t)), alpha = Prop(l.alpha.at(t)),
                tiltX = Prop(l.tiltX.at(t)), tiltY = Prop(l.tiltY.at(t)))
        }
    }

    fun seekKey(local: Long) {
        val l = selectedLayer ?: return
        seek(l.startMs + local)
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
        val marked = multi ?: setOfNotNull(selected)
        val ids = marked - project.layers.filter { it.locked }.map { it.id }.toSet()
        if (ids.isEmpty()) { if (marked.isNotEmpty()) message = "La capa está bloqueada"; return }
        commit(project.copy(
            clips = project.clips.filterNot { it.id in ids },
            layers = project.layers.filterNot { it.id in ids }))
        selected = null
        multi = null
    }

    fun duplicate() {
        selectedClip?.let { c ->
            val list = project.clips.toMutableList()
            list.add(list.indexOf(c) + 1, c.copy(id = newId()))
            commit(project.copy(clips = list))
            return
        }
        val copies = targets.map { it.copy(id = newId()) }
        if (copies.isEmpty()) return
        commit(project.copy(layers = project.layers + copies))
        if (multi != null) multi = copies.map { it.id }.toSet() else select(copies.single().id)
    }

    // --- Cambios de tiempo sobre varias capas ---

    fun sameStart() {
        val start = targets.minOfOrNull { it.startMs } ?: return
        apply { it.copy(startMs = start) }
    }

    fun sameDuration() {
        val dur = targets.firstOrNull()?.durMs ?: return
        apply { it.copy(durMs = if (it.kind.fromFile) minOf(dur, it.srcMs - it.trimMs) else dur) }
    }

    /** Hace que entren una detrás de otra, con un pequeño desfase. */
    fun stagger() {
        val order = targets.sortedBy { it.startMs }
        val start = order.firstOrNull()?.startMs ?: return
        val index = order.mapIndexed { i, l -> l.id to i }.toMap()
        apply { it.copy(startMs = start + index.getValue(it.id) * 300L) }
    }

    // --- Unir y separar ---

    fun group() {
        val chosen = targets.filter { it.kind != Kind.AUDIO && it.kind != Kind.FX && it.kind != Kind.CAMERA && !it.locked }
        if (chosen.size < 2) { message = "Elegí al menos dos capas visibles"; return }
        val start = chosen.minOf { it.startMs }
        val group = Layer(newId(), Kind.GROUP, start, chosen.maxOf { it.endMs } - start,
            children = chosen.map { it.copy(startMs = it.startMs - start) })
        val at = project.layers.indexOfLast { l -> chosen.any { it.id == l.id } }
        val list = project.layers.toMutableList()
        list[at] = group
        list.removeAll { l -> chosen.any { it.id == l.id } }
        commit(project.copy(layers = list))
        multi = null
        select(group.id)
    }

    fun ungroup() {
        val g = selectedLayer?.takeIf { it.kind == Kind.GROUP } ?: return
        val s = g.scale.at(localTime)
        val turn = g.rotation.at(localTime)
        val opacity = g.alpha.at(localTime)
        val cx = g.x.at(localTime)
        val cy = g.y.at(localTime)
        val aspect = project.ratio.h.toFloat() / project.ratio.w
        val rad = Math.toRadians(turn.toDouble())
        val cos = kotlin.math.cos(rad).toFloat()
        val sin = kotlin.math.sin(rad).toFloat()
        fun Prop.map(f: (Float) -> Float) = copy(base = f(base), keys = keys.map { it.copy(v = f(it.v)) })
        // Cada capa conserva dónde se veía dentro del grupo.
        val free = g.children.map { c ->
            val animated = c.x.keys.isNotEmpty() || c.y.keys.isNotEmpty()
            var x = c.x
            var y = c.y
            if (!animated) {
                val dx = (c.x.base - 0.5f) * s
                val dy = (c.y.base - 0.5f) * s * aspect
                x = Prop(cx + dx * cos - dy * sin)
                y = Prop(cy + (dx * sin + dy * cos) / aspect)
            } else {
                x = x.map { cx + (it - 0.5f) * s }
                y = y.map { cy + (it - 0.5f) * s }
            }
            c.copy(id = newId(), startMs = g.startMs + c.startMs, x = x, y = y,
                scale = c.scale.map { it * s }, rotation = c.rotation.map { it + turn }, alpha = c.alpha.map { it * opacity })
        }
        commit(project.copy(layers = project.layers.flatMap { if (it.id == g.id) free else listOf(it) }))
        selected = null
        multi = free.map { it.id }.toSet()
    }

    // --- Dibujo ---

    fun startDrawing(pencil: Boolean) {
        playing = false
        selected = null
        multi = null
        draft = Draft(pencil = pencil, color = 0xFFFFFFFF.toInt())
    }

    /** Abre los puntos de un dibujo ya hecho para moverlos. */
    fun editPoints() {
        val l = selectedLayer?.takeIf { it.kind == Kind.PATH } ?: return
        playing = false
        val t = localTime
        val aspect = project.ratio.h.toFloat() / project.ratio.w
        val rad = Math.toRadians(l.rotation.at(t).toDouble())
        val cos = kotlin.math.cos(rad).toFloat()
        val sin = kotlin.math.sin(rad).toFloat()
        val s = l.scale.at(t)
        val points = l.points.map {
            Pt(l.x.at(t) + (it.x * cos - it.y * sin) * s, l.y.at(t) * aspect + (it.x * sin + it.y * cos) * s, it.smooth)
        }
        draft = Draft(false, points, l.color, l.stroke, l.filled, l.closed, l.id)
    }

    fun finishDrawing() {
        val d = draft ?: return
        draft = null
        if (d.points.size < 2) return
        val aspect = project.ratio.h.toFloat() / project.ratio.w
        val old = d.editing?.let { id -> project.layers.find { it.id == id } }
        if (old != null) {
            val t = (playhead - old.startMs).coerceIn(0, old.durMs)
            val rad = Math.toRadians(-old.rotation.at(t).toDouble())
            val cos = kotlin.math.cos(rad).toFloat()
            val sin = kotlin.math.sin(rad).toFloat()
            val s = old.scale.at(t).coerceAtLeast(0.01f)
            val points = d.points.map {
                val dx = it.x - old.x.at(t)
                val dy = it.y - old.y.at(t) * aspect
                Pt((dx * cos - dy * sin) / s, (dx * sin + dy * cos) / s, it.smooth)
            }
            commit(project.copy(layers = project.layers.map {
                if (it.id == old.id) it.copy(points = points, color = d.color, stroke = d.stroke, filled = d.filled, closed = d.closed)
                else it
            }))
            select(old.id)
            return
        }
        val cx = (d.points.minOf { it.x } + d.points.maxOf { it.x }) / 2
        val cy = (d.points.minOf { it.y } + d.points.maxOf { it.y }) / 2
        addLayer(Layer(newId(), Kind.PATH, newStart(), 3000, color = d.color, x = Prop(cx), y = Prop(cy / aspect),
            points = d.points.map { it.copy(x = it.x - cx, y = it.y - cy) },
            stroke = d.stroke, filled = d.filled, closed = d.closed))
    }

    // --- Subtítulos ---

    private var workJob: Job? = null

    fun cancelWork() {
        workJob?.cancel()
        workJob = null
        working = null
    }

    private fun addSubtitles(words: List<Word>, start: Long, dur: Long) {
        multi = null
        addLayer(Layer(newId(), Kind.SUBS, start, dur, words = words, y = Prop(0.76f)))
    }

    /** Reparte un texto escrito a mano a lo largo del video desde el cursor. */
    fun manualSubtitles(text: String) {
        val list = text.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (list.isEmpty()) return
        val start = newStart()
        val room = (project.durationMs - start).takeIf { it > 500 } ?: (list.size * 400L)
        val each = (room / list.size).coerceIn(150, 600)
        addSubtitles(list.mapIndexed { i, w -> Word(w, i * each, (i + 1) * each) }, start, maxOf(each * list.size + 300, 500))
    }

    /** Escucha las voces y crea los subtítulos. [fromVideo]: videos de la línea de tiempo o pistas de audio. */
    fun autoSubtitles(lang: Lang, fromVideo: Boolean) {
        if (working != null) return
        playing = false
        val snapshot = project
        val target = info?.id
        val sources = if (fromVideo) {
            snapshot.clips.mapIndexedNotNull { i, c ->
                if (c.isImage) null
                else Source(c.uri, c.trimMs, c.sourceMs(c.durMs), snapshot.clipStart(i), c.speed)
            }
        } else {
            snapshot.layers.filter { it.kind == Kind.AUDIO }
                .map { Source(it.uri, it.trimMs, it.trimMs + it.durMs, it.startMs, 1f) }
        }
        if (sources.isEmpty()) {
            message = if (fromVideo) "No hay videos en la línea de tiempo" else "No hay pistas de audio"
            return
        }
        working = "Preparando…"
        workJob = viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    Transcriber.run(getApplication(), lang, sources, check = { ensureActive() }) { text -> working = text }
                }
            }
            if (!isActive || info?.id != target) return@launch
            working = null
            result.onSuccess { words ->
                if (words.isEmpty()) message = "No se reconoció ninguna voz"
                else addSubtitles(words, 0, maxOf(project.durationMs, words.last().endMs + 500))
            }.onFailure {
                message = "No se pudieron crear los subtítulos: ${it.message}"
            }
        }
    }

    /** Cambia el texto de una palabra; si queda vacío, se quita. */
    fun setWords(words: List<Word>) = apply { if (it.kind == Kind.SUBS) it.copy(words = words) else it }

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
    /** Cuadro del video (o la foto) bajo el cursor, tal como se ve sin capas. */
    private fun frameAt(c: Clip, at: Long): Bitmap? =
        if (c.isImage) renderer.bitmap(c.uri) else MediaMetadataRetriever().let { r ->
            try {
                r.setDataSource(getApplication<Application>(), Uri.parse(c.uri))
                r.getFrameAtTime(c.sourceMs(at) * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
            } catch (e: Exception) { null } finally { r.release() }
        }

    /** Deja quieto el cuadro actual durante unos segundos, en medio del clip. */
    fun freeze() {
        val i = project.clipIndexAt(playhead)
        val c = project.clips.getOrNull(i)?.takeIf { !it.isImage } ?: run { message = "Elegí un punto sobre un video"; return }
        val at = playhead - project.clipStart(i)
        playing = false
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) {
                val bmp = frameAt(c, at) ?: return@withContext null
                val dir = java.io.File(getApplication<Application>().filesDir, "frames").apply { mkdirs() }
                java.io.File(dir, "${System.currentTimeMillis()}.png").also { f ->
                    f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }.let { it to bmp }
            }
            if (file == null) { message = "No se pudo tomar el cuadro"; return@launch }
            val (f, bmp) = file
            snapshot()
            val frozen = Clip(newId(), Uri.fromFile(f).toString(), true, 600_000, 0, 2000, bmp.width, bmp.height)
            val parts = mutableListOf<Clip>()
            if (at >= MIN_MS) parts += c.copy(durMs = at)
            parts += frozen
            if (c.durMs - at >= MIN_MS) parts += c.copy(id = newId(), trimMs = c.sourceMs(at), durMs = c.durMs - at)
            val list = project.clips.toMutableList()
            list.removeAt(i)
            list.addAll(i, parts)
            commit(project.copy(clips = list))
        }
    }

    /** Guarda en la galería, como foto, lo que se ve en el cursor. */
    fun saveFrame() {
        val i = project.clipIndexAt(playhead)
        if (project.clips.getOrNull(i) == null) { message = "No hay nada que guardar"; return }
        val t = playhead
        val p = project
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val out = frame(p, t)
                    val resolver = getApplication<Application>().contentResolver
                    val values = android.content.ContentValues().apply {
                        put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "Droxm_${System.currentTimeMillis()}.png")
                        put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
                        put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/DroxmStudio")
                    }
                    val uri = resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
                    resolver.openOutputStream(uri)!!.use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }.isSuccess
            }
            message = if (ok) "Cuadro guardado en Imágenes/DroxmStudio" else "No se pudo guardar el cuadro"
        }
    }

    fun copyStyle() { copiedStyle = selectedLayer; message = "Estilo copiado" }

    fun pasteStyle() {
        val src = copiedStyle ?: return
        apply { it.copy(color = src.color, font = src.font, fx = src.fx, mask = src.mask,
            animIn = src.animIn, animOut = src.animOut, stroke = src.stroke) }
    }

    fun toggleHidden() = apply { it.copy(hidden = !it.hidden) }

    fun split() {
        val layer = selectedLayer
        if (layer?.locked == true) { message = "La capa está bloqueada"; return }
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
            if (l.locked) { message = "La capa está bloqueada"; return }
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
                val max = if (l.kind.fromFile) l.srcMs - l.trimMs else Long.MAX_VALUE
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

    // --- Efectos, capas, fondos, sonidos y voz ---

    /** Elige el clip bajo el cursor (si no hay uno elegido) y abre un panel de clip. */
    fun openOnClip(name: String) {
        val c = selectedClip ?: project.clips.getOrNull(project.clipIndexAt(playhead))
        if (c == null) { message = "Agregá un video o una foto primero"; return }
        select(c.id)
        panel = name
    }

    /** Abre la cámara libre: elige la que ya hay bajo el cursor o crea una para todo el video. */
    fun addCamera() {
        if (project.clips.isEmpty()) { message = "Agregá un video o una foto primero"; return }
        val old = project.layers.lastOrNull { it.kind == Kind.CAMERA && it.visibleAt(playhead) }
        if (old != null) select(old.id) else addLayer(Layer(newId(), Kind.CAMERA, 0, project.durationMs))
        panel = "Cámara"
    }

    fun addFx(fx: VideoFx) {
        if (project.clips.isEmpty()) { message = "Agregá un video o una foto primero"; return }
        val start = newStart()
        addLayer(Layer(newId(), Kind.FX, start, minOf(2500, project.durationMs - start).coerceAtLeast(MIN_MS), videoFx = fx))
        playRange(start, start + 2000)
    }

    private fun editById(id: Long, f: (Layer) -> Layer) =
        commit(project.copy(layers = project.layers.map { if (it.id == id) f(it) else it }))

    fun toggleHidden(id: Long) = editById(id) { it.copy(hidden = !it.hidden) }
    fun toggleLock(id: Long) = editById(id) { it.copy(locked = !it.locked) }

    fun moveOrder(id: Long, step: Int) {
        val list = project.layers.toMutableList()
        val i = list.indexOfFirst { it.id == id }
        val j = i + step
        if (i < 0 || j !in list.indices) return
        list[i] = list[j].also { list[j] = list[i] }
        commit(project.copy(layers = list))
    }

    /** Con el imán, el borde que quede cerca de un corte, del cursor o de otra capa se pega a él. */
    fun snap(start: Long, layer: Layer, reach: Long): Long {
        if (!magnet) return start
        val marks = mutableListOf(0L, playhead)
        for (i in 0..project.clips.size) marks += project.clipStart(i)
        for (l in project.layers) if (l.id != layer.id) {
            marks += l.startMs
            marks += l.endMs
            l.beats.forEach { b -> if (b - l.trimMs in 0..l.durMs) marks += l.startMs + b - l.trimMs }
        }
        val moves = marks.flatMap { listOf(it - start, it - start - layer.durMs) }
        val best = moves.minByOrNull { kotlin.math.abs(it) } ?: return start
        return if (kotlin.math.abs(best) <= reach) (start + best).coerceAtLeast(0) else start
    }

    fun transitionToAll() {
        val t = selectedClip?.transition ?: return
        commit(project.copy(clips = project.clips.map { it.copy(transition = t) }))
        message = "Transición aplicada a todos los cortes"
    }

    fun resetColor() {
        snapshot()
        editClip { it.copy(filter = Filter.NONE, filterAmount = 1f, bright = 0f, contrast = 1f, saturation = 1f,
            exposure = 0f, temp = 0f, tint = 0f) }
    }

    /** Agrega un fondo liso o degradado como si fuera una foto. */
    fun addBackground(from: Int, to: Int) {
        val bmp = Bitmap.createBitmap(project.ratio.w, project.ratio.h, Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(bmp).drawPaint(android.graphics.Paint().apply {
            shader = android.graphics.LinearGradient(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat(), from, to,
                android.graphics.Shader.TileMode.CLAMP)
        })
        val dir = java.io.File(getApplication<Application>().filesDir, "frames").apply { mkdirs() }
        val file = java.io.File(dir, "bg_${newId()}.png")
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val clip = Clip(newId(), Uri.fromFile(file).toString(), true, 600_000, 0, 3000, bmp.width, bmp.height)
        commit(project.copy(clips = project.clips + clip))
        loadThumb(clip)
    }

    /** Fondo generado (animado): va debajo de las demás capas y dura todo el video. */
    fun addBackdrop(effects: List<Effect>) {
        if (project.clips.isEmpty()) addBackground(0xFF0B0B12.toInt(), 0xFF0B0B12.toInt())
        val layer = Layer(newId(), Kind.BACKDROP, 0, project.durationMs, effects = effects)
        commit(project.copy(layers = listOf(layer) + project.layers))
        select(layer.id)
    }

    fun addSound(sound: Sound) {
        if (project.clips.isEmpty()) { message = "Agregá un video o una foto primero"; return }
        addAudio(Uri.fromFile(sound.file(getApplication())))
    }

    /** Graba la voz mientras se reproduce el video desde el cursor. */
    @Suppress("DEPRECATION")
    fun startRecording() {
        if (recording) return
        if (project.clips.isEmpty()) { message = "Agregá un video o una foto primero"; return }
        val dir = java.io.File(getApplication<Application>().filesDir, "voice").apply { mkdirs() }
        val file = java.io.File(dir, "${System.currentTimeMillis()}.m4a")
        val r = android.media.MediaRecorder()
        runCatching {
            r.setAudioSource(android.media.MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(android.media.MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(android.media.MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(44100)
            r.setAudioEncodingBitRate(128_000)
            r.setOutputFile(file.absolutePath)
            r.prepare()
            r.start()
        }.onFailure { r.release(); message = "No se pudo usar el micrófono"; return }
        recorder = r
        recordFile = file
        recordStart = newStart()
        playhead = recordStart
        recording = true
        stopAt = null
        playing = true
    }

    fun stopRecording() {
        val r = recorder ?: return
        recorder = null
        recording = false
        playing = false
        val ok = runCatching { r.stop() }.isSuccess
        r.release()
        val file = recordFile ?: return
        if (ok) addAudio(Uri.fromFile(file), recordStart) else { file.delete(); message = "La grabación fue muy corta" }
    }

    // --- Procesos largos: video sobre video, invertir, ruido y ritmo ---

    /** Corre [block] en segundo plano con el cartel de avance; [done] solo si sigue abierto el mismo proyecto. */
    private fun <T> task(title: String, block: (check: () -> Unit, progress: (Int) -> Unit) -> T, done: (T) -> Unit) {
        if (working != null) return
        playing = false
        val target = info?.id
        working = title
        workJob = viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) { block({ ensureActive() }) { working = "$title $it%" } }
            }
            if (!isActive || info?.id != target) return@launch
            working = null
            result.onSuccess(done).onFailure { message = it.message ?: "No se pudo completar" }
        }
    }

    private fun folder(name: String) = java.io.File(getApplication<Application>().filesDir, name).apply { mkdirs() }

    fun addVideoLayer(uri: Uri) {
        if (project.clips.isEmpty()) { message = "Agregá primero el video o la foto de fondo"; return }
        keep(uri)
        val meta = runCatching { metadata(uri) }.getOrNull()
        if (meta == null || meta.durMs < MIN_MS) { message = "No se pudo abrir el video"; return }
        val start = newStart()
        val dur = minOf(meta.durMs, PIP_MAX_MS)
        val dir = java.io.File(folder("pip"), "${newId()}")
        task("Preparando video…", { check, progress ->
            extractFrames(getApplication(), uri.toString(), dir, dur, check, progress)
        }) {
            val length = minOf(dur, project.durationMs - start).coerceAtLeast(MIN_MS)
            val video = Layer(newId(), Kind.VIDEO, start, length, uri = dir.absolutePath, srcMs = dur, scale = Prop(1.2f))
            // El sonido va como pista aparte, para poder bajarlo o borrarlo.
            val sound = if (meta.hasAudio) Layer(newId(), Kind.AUDIO, start, length, uri = uri.toString(), srcMs = meta.durMs) else null
            commit(project.copy(layers = project.layers + listOfNotNull(sound, video)))
            select(video.id)
        }
    }

    fun reverse() {
        val c = selectedClip?.takeIf { !it.isImage } ?: return
        val span = (c.durMs * c.speed).toLong()
        if (span > REVERSE_MAX_MS) { message = "Para invertir, dividí el clip en partes de hasta 15 segundos"; return }
        val file = java.io.File(folder("reversed"), "${newId()}.mp4")
        task("Invirtiendo…", { check, progress ->
            reverseVideo(getApplication(), c.uri, c.trimMs, c.trimMs + span, file, check, progress)
        }) { (w, h) ->
            val turned = c.copy(uri = Uri.fromFile(file).toString(), trimMs = 0, srcMs = span, width = w, height = h)
            commit(project.copy(clips = project.clips.map { if (it.id == c.id) turned else it }))
            loadThumb(turned)
            message = "Video invertido (sin sonido). Con Deshacer vuelve el original."
        }
    }

    fun reduceNoise() {
        val l = selectedLayer?.takeIf { it.kind == Kind.AUDIO } ?: return
        val file = java.io.File(folder("voice"), "clean_${newId()}.wav")
        task("Quitando ruido…", { check, _ -> writeWav(denoise(decodeAudio(getApplication(), l.uri, check)), file) }) {
            val uri = Uri.fromFile(file).toString()
            commit(project.copy(layers = project.layers.map { if (it.id == l.id) it.copy(uri = uri) else it }))
            message = "Ruido reducido"
        }
    }

    fun detectBeats() {
        val l = selectedLayer?.takeIf { it.kind == Kind.AUDIO } ?: return
        task("Buscando el ritmo…", { check, _ -> findBeats(decodeAudio(getApplication(), l.uri, check)) }) { beats ->
            if (beats.isEmpty()) { message = "No se encontraron golpes claros"; return@task }
            commit(project.copy(layers = project.layers.map { if (it.id == l.id) it.copy(beats = beats) else it }))
            message = "${beats.size} golpes marcados: con el imán, las capas se pegan a ellos"
        }
    }

    fun export(gif: Boolean = false, quality: Int = -1, fps: Int = 0) {
        val hd = if (quality < 0) info?.hd ?: true else quality >= 1
        val uhd = if (quality < 0) info?.uhd ?: false else quality == 2
        if (project.clips.isEmpty() || exporting != null) return
        playing = false
        exporting = 0
        lastExport = null
        exporter.start(project, hd, uhd, gif, fps) { error ->
            lastExport = ExportState(error == null, exporter.saved, error)
            progressJob?.cancel()
            exporting = null
            message = error ?: if (gif) "GIF guardado en Imágenes/DroxmStudio" else "Guardado en Movies/DroxmStudio"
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
        tunnel.stop()
        server?.stop()
        stopRecording()
        cancelWork()
        flush()
        exporter.cancel()
    }
}

class ExportState(val ok: Boolean, val file: String?, val error: String?)

/** Dibujo en curso: puntos en anchos de pantalla, absolutos. */
data class Draft(
    val pencil: Boolean,
    val points: List<Pt> = emptyList(),
    val color: Int,
    val stroke: Float = 0.012f,
    val filled: Boolean = false,
    val closed: Boolean = false,
    val editing: Long? = null,
)

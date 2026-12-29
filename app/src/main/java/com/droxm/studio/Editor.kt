package com.droxm.studio

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val AccentBrush = Brush.horizontalGradient(listOf(Color(0xFF7C5CFF), Color(0xFF7C5CFF)))

/** Paneles para explorar contenido: ocupan más pantalla. Los de edición dejan ver el video y el cursor. */
private val BROWSE = setOf("Medios", "Audio", "Stickers", "Efectos", "Capas", "Subtítulos")

private fun time(ms: Long) = "%02d:%02d.%d".format(ms / 60000, ms / 1000 % 60, ms / 100 % 10)

@Composable
fun Editor(vm: EditorViewModel) {
    var full by remember { mutableStateOf(false) }
    BackHandler {
        when {
            vm.draft != null -> vm.draft = null
            full -> full = false
            vm.panel != null -> vm.panel = null
            vm.multi != null -> vm.endMulti()
            vm.selected != null -> vm.select(null)
            else -> vm.close()
        }
    }
    val view = LocalView.current
    val busy = vm.exporting != null || vm.playing || vm.working != null
    DisposableEffect(busy) {
        view.keepScreenOn = busy
        onDispose { view.keepScreenOn = false }
    }

    val picker = rememberPickers(vm)

    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        Column(Modifier.fillMaxSize()) {
            if (!full) TopBar(vm)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                Preview(vm, Modifier.fillMaxSize().padding(6.dp), onAdd = picker.media)
                if (vm.draft == null) Column(Modifier.align(Alignment.BottomEnd).padding(end = 8.dp, bottom = 4.dp)) {
                    FloatButton(if (full) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen, "Pantalla completa", false) { full = !full }
                    FloatButton(Icons.Rounded.GridOn, "Guías", vm.guides) { vm.guides = !vm.guides }
                }
            }
            if (vm.draft != null) {
                DrawingBar(vm)
            } else {
                Transport(vm)
                if (vm.recording) Row(Modifier.fillMaxWidth().padding(12.dp), Arrangement.Center) {
                    Pill("■  Detener grabación", onClick = vm::stopRecording)
                } else if (!full) {
                    Box {
                        Timeline(vm, Modifier.fillMaxWidth().height(218.dp))
                        Box(Modifier.align(Alignment.BottomEnd).padding(8.dp).size(44.dp).clip(RoundedCornerShape(14.dp))
                            .background(Accent).clickable { vm.panel = "Medios" }, Alignment.Center) {
                            Icon(Icons.Rounded.Add, "Añadir", tint = Color.White)
                        }
                    }
                    // El panel tapa la barra: no se compone para que no reciba toques por debajo.
                    if (vm.panel == null) Dock(vm) else Spacer(Modifier.height(68.dp))
                }
            }
        }
        if (vm.draft == null && !vm.recording && !full) Sheet(vm, picker, Modifier.align(Alignment.BottomCenter))
    }

    vm.exporting?.let { progress ->
        Busy("Exportando… $progress%", progress / 100f, vm::cancelExport)
    }
    vm.working?.let { text ->
        Busy(text, Regex("""(\d+)%""").find(text)?.groupValues?.get(1)?.toFloat()?.div(100), vm::cancelWork)
    }
}

@Composable
private fun FloatButton(icon: ImageVector, label: String, on: Boolean, onClick: () -> Unit) {
    Box(Modifier.padding(bottom = 4.dp).size(34.dp).clip(RoundedCornerShape(10.dp)).background(Color(0x99000000))
        .clickable(onClick = onClick), Alignment.Center) {
        Icon(icon, label, Modifier.size(20.dp), tint = if (on) Accent else Color.White)
    }
}

@Composable
private fun Busy(title: String, progress: Float?, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text(title, fontSize = 17.sp) },
        text = {
            if (progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        },
        confirmButton = { TextButton(onClick = onCancel) { Text("Cancelar") } },
    )
}

@Composable
private fun TopBar(vm: EditorViewModel) {
    if (vm.info == null) return
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 8.dp, end = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        SmallButton(Icons.Rounded.Home, "Volver al inicio", onClick = vm::close)
        SmallButton(Icons.AutoMirrored.Rounded.Undo, "Deshacer", vm.canUndo, onClick = vm::undo)
        SmallButton(Icons.AutoMirrored.Rounded.Redo, "Rehacer", vm.canRedo, onClick = vm::redo)
        Spacer(Modifier.weight(1f))
        Text("${vm.project.ratio.label} ▾", fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.clip(RoundedCornerShape(50)).background(Surface2)
                .clickable { vm.panel = "Formato" }.padding(horizontal = 12.dp, vertical = 8.dp))
        Spacer(Modifier.width(6.dp))
        Pill("Exportar", enabled = vm.project.clips.isNotEmpty()) { vm.panel = "Exportar" }
    }
}

@Composable
fun Pill(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier.clip(RoundedCornerShape(50))
            .then(if (enabled) Modifier.background(AccentBrush) else Modifier.background(Surface2))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 18.dp, vertical = 9.dp),
        Alignment.Center,
    ) { Text(label, color = if (enabled) Color.White else Muted, fontWeight = FontWeight.SemiBold, fontSize = 14.sp) }
}

@Composable
private fun Transport(vm: EditorViewModel) {
    ProgressBar(vm, Modifier.padding(horizontal = 12.dp).fillMaxWidth().height(14.dp).testTag("progreso"))
    Row(Modifier.fillMaxWidth().height(42.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).testTag("tiempo").semantics(mergeDescendants = true) {}) {
            Text("${time(vm.playhead)} / ${time(vm.project.durationMs)}", color = Muted, fontSize = 12.sp, maxLines = 1)
        }
        SmallButton(if (vm.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Reproducir", onClick = vm::togglePlay)
        Row(Modifier.weight(1f), Arrangement.End) {
            SmallButton(Icons.Rounded.Diamond, "Keyframe", vm.selectedLayer != null, onClick = vm::toggleKey)
            SmallButton(Icons.Rounded.AlignHorizontalCenter, "Imán", on = vm.magnet) { vm.magnet = !vm.magnet }
            SmallButton(Icons.Rounded.Checklist, "Seleccionar varias", vm.project.layers.isNotEmpty(), vm.multi != null) {
                if (vm.multi == null) vm.startMulti() else vm.endMulti()
            }
            SmallButton(Icons.Rounded.Layers, "Ver capas") { vm.panel = if (vm.panel == "Capas") null else "Capas" }
        }
    }
}

/** Barra de progreso fina: salta donde se toca y sigue al dedo. */
@Composable
private fun ProgressBar(vm: EditorViewModel, modifier: Modifier) {
    Canvas(modifier.pointerInput(Unit) {
        awaitEachGesture {
            fun go(x: Float) = vm.seek((x.toDouble() / size.width * vm.project.durationMs).toLong())
            val down = awaitFirstDown()
            down.consume()
            go(down.position.x)
            drag(down.id) { go(it.position.x); it.consume() }
        }
    }) {
        val total = vm.project.durationMs
        val x = if (total > 0) size.width * vm.playhead / total else 0f
        val y = size.height / 2
        drawLine(Surface3, Offset(0f, y), Offset(size.width, y), 3.dp.toPx(), StrokeCap.Round)
        drawLine(Accent, Offset(0f, y), Offset(x, y), 3.dp.toPx(), StrokeCap.Round)
        drawCircle(Color.White, 5.dp.toPx(), Offset(x, y))
    }
}

@Composable
private fun SmallButton(
    icon: ImageVector, label: String, enabled: Boolean = true, on: Boolean = false, onClick: () -> Unit,
) {
    Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(if (on) Surface3 else Color.Transparent)
        .clickable(enabled = enabled, onClick = onClick), Alignment.Center) {
        Icon(icon, label, Modifier.size(21.dp),
            tint = if (!enabled) Surface3 else if (on) Accent2 else LocalContentColor.current)
    }
}

/** Barra inferior plana: cambia según lo que esté elegido. */
@Composable
private fun Dock(vm: EditorViewModel) {
    var writing by remember { mutableStateOf(false) }
    val scroll = key(vm.selected, vm.multi != null) { rememberScrollState() }

    Column(Modifier.fillMaxWidth().background(Surface1)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Surface3))
        Row(Modifier.fillMaxWidth().height(67.dp), verticalAlignment = Alignment.CenterVertically) {
            if (vm.selected != null) Box(Modifier.width(48.dp).fillMaxHeight().background(Surface2)
                .clickable { vm.select(null) }, Alignment.Center) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Deseleccionar", Modifier.size(21.dp))
            }
            Row(Modifier.weight(1f).horizontalScroll(scroll)) {
                toolsFor(vm).forEach { tool ->
                    Column(Modifier.width(66.dp).fillMaxHeight().clickable {
                        when (tool.label) {
                            "Texto" -> writing = true
                            "Dividir" -> vm.split()
                            "Duplicar" -> vm.duplicate()
                            "Borrar" -> vm.delete()
                            "Agrupar" -> if (vm.multi == null) vm.startMulti() else vm.panel = "Agrupar"
                            // Estas actúan sobre el clip que está bajo el cursor.
                            "Filtros", "Transición", "Ajustes" -> vm.openOnClip(tool.label)
                            "3D" -> if (vm.targets.isEmpty()) vm.openOnClip(tool.label) else vm.panel = tool.label
                            "Cámara" -> vm.addCamera()
                            else -> vm.panel = tool.label
                        }
                    }, Arrangement.Center, Alignment.CenterHorizontally) {
                        Icon(tool.icon, null, Modifier.size(22.dp), tint = Muted)
                        Spacer(Modifier.height(4.dp))
                        Text(tool.label, fontSize = 11.sp, color = Muted, maxLines = 1)
                    }
                }
            }
        }
    }

    if (writing) TextDialog("Texto nuevo", "", { writing = false }) { vm.addText(it); writing = false }
}

/** Panel que sube desde abajo, con pestañas y contenido. */
@Composable
private fun Sheet(vm: EditorViewModel, picker: Pickers, modifier: Modifier) {
    val title = vm.panel ?: return
    var tall by remember(title) { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    val size = when {
        tall -> Modifier.fillMaxHeight(0.92f)
        title in BROWSE -> Modifier.fillMaxHeight(0.56f)
        else -> Modifier.height(286.dp)
    }
    Column(modifier.fillMaxWidth().then(size).clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
        .background(Surface1).pointerInput(Unit) { detectTapGestures { } }) {
        // Tocar la barrita agranda el panel.
        Box(Modifier.fillMaxWidth().height(18.dp).clickable { tall = !tall }.testTag("agrandar"), Alignment.Center) {
            Box(Modifier.width(40.dp).height(4.dp).clip(CircleShape).background(Surface3))
        }
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.weight(1f))
            SmallButton(Icons.Rounded.Check, "Listo") { vm.panel = null }
        }
        key(title) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 16.dp)) {
                PanelContent(vm, title, picker, onWrite = { writing = true }) { vm.panel = null }
            }
        }
    }

    if (writing) TextDialog("Texto nuevo", "", { writing = false }) { vm.addText(it); writing = false }
}

private class ToolItem(val label: String, val icon: ImageVector)

private fun toolsFor(vm: EditorViewModel): List<ToolItem> {
    fun item(label: String, icon: ImageVector) = ToolItem(label, icon)
    val split = item("Dividir", Icons.Rounded.ContentCut)
    val anim = item("Animación", Icons.Rounded.Animation)
    val curves = item("Curvas", Icons.Rounded.Timeline)
    val transform = item("Transformar", Icons.Rounded.Crop)
    val style = item("Estilo", Icons.Rounded.Palette)
    val copy = item("Duplicar", Icons.Rounded.ContentCopy)
    val group = item("Agrupar", Icons.Rounded.Layers)
    val delete = item("Borrar", Icons.Rounded.Delete)
    val more = item("Más", Icons.Rounded.MoreHoriz)
    val effects = item("Efectos", Icons.Rounded.AutoFixHigh)
    val space = item("3D", Icons.Rounded.ViewInAr)
    val camera = item("Cámara", Icons.Rounded.Videocam)
    val stack = item("FX", Icons.Rounded.BlurOn)
    val volume = item("Volumen", Icons.Rounded.VolumeUp)
    val layer = vm.selectedLayer
    val clip = vm.selectedClip
    val end = listOf(copy, group, more, delete)
    return when {
        vm.multi != null -> listOf(anim, style, stack, space, transform, group, more)
        clip != null -> listOfNotNull(split,
            if (clip.isImage) null else item("Velocidad", Icons.Rounded.Speed),
            if (clip.isImage) null else volume,
            anim, space, transform, effects, item("Filtros", Icons.Rounded.FilterVintage), item("Ajustes", Icons.Rounded.Tune),
            item("Transición", Icons.Rounded.Compare), copy, more, delete)
        layer?.kind == Kind.AUDIO -> listOf(split, volume, item("Fundido", Icons.Rounded.GraphicEq), copy, more, delete)
        layer?.kind == Kind.FX -> listOf(split, item("Intensidad", Icons.Rounded.Tune), copy, more, delete)
        layer?.kind == Kind.CAMERA -> listOf(camera, curves, split, copy, more, delete)
        layer?.kind == Kind.BACKDROP -> listOf(stack, curves, split, copy, more, delete)
        layer?.kind == Kind.SUBS -> listOf(item("Plantilla", Icons.Rounded.AutoAwesome),
            item("Palabras", Icons.Rounded.Edit), stack, space, transform, curves, split) + end
        layer?.kind == Kind.IMAGE || layer?.kind == Kind.VIDEO ->
            listOf(style, stack, space, item("Croma", Icons.Rounded.Colorize), anim, transform, curves, split) + end
        layer != null -> listOf(style, stack, space, anim, transform, curves, split) + end
        else -> listOf(item("Medios", Icons.Rounded.Image), item("Audio", Icons.Rounded.MusicNote),
            item("Texto", Icons.Rounded.TextFields), item("Stickers", Icons.Rounded.StarOutline), effects, space, camera, item("Fondos", Icons.Rounded.Wallpaper),
            item("Filtros", Icons.Rounded.FilterVintage), item("Transición", Icons.Rounded.Compare),
            item("Ajustes", Icons.Rounded.Tune), item("Subtítulos", Icons.Rounded.Subtitles),
            item("Capas", Icons.Rounded.Layers), item("Vectores", Icons.Rounded.Draw),
            item("IA", Icons.Rounded.SmartToy))
    }
}

/** Botón con icono redondo, para las cuadrículas de acciones. */
@Composable
fun ToolButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier.width(72.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(Surface2), Alignment.Center) {
            Icon(icon, null, Modifier.size(22.dp))
        }
        Spacer(Modifier.height(4.dp))
        Text(label, fontSize = 11.sp, maxLines = 1)
    }
}

class Pickers(
    val media: () -> Unit, val image: () -> Unit, val music: () -> Unit,
    val videoAudio: () -> Unit, val record: () -> Unit, val overlayVideo: () -> Unit,
)

@Composable
private fun rememberPickers(vm: EditorViewModel): Pickers {
    // Selector de fotos y videos del sistema; en celulares sin él, abre el de archivos.
    val media = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) {
        if (it.isNotEmpty()) vm.addMedia(it)
    }
    val image = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(vm::addImage) }
    val overlay = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(vm::addVideoLayer) }
    val music = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::addAudio) }
    val context = LocalContext.current
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) vm.startRecording() else vm.message = "Sin permiso de micrófono no se puede grabar"
    }
    return Pickers(
        { media.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
        { image.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
        { music.launch(arrayOf("audio/*")) },
        { music.launch(arrayOf("video/*")) },
        {
            vm.panel = null
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) vm.startRecording()
            else mic.launch(Manifest.permission.RECORD_AUDIO)
        },
        { overlay.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) },
    )
}

@Composable
fun TextDialog(title: String, initial: String, onClose: () -> Unit, onDone: (String) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = { OutlinedTextField(value, { value = it }) },
        confirmButton = { TextButton(enabled = value.isNotBlank(), onClick = { onDone(value) }) { Text("Aceptar") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancelar") } },
    )
}

/** Controles mientras se dibuja sobre la vista previa. */
@Composable
private fun DrawingBar(vm: EditorViewModel) {
    val d = vm.draft ?: return
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
        .background(Surface1).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(
            if (d.pencil) "Dibujá con el dedo sobre el video"
            else "Tocá para poner puntos · arrastrá para moverlos · tocá uno para volverlo esquina o curva",
            color = Muted, fontSize = 12.sp,
        )
        Spacer(Modifier.height(8.dp))
        Swatches(d.color) { vm.draft = d.copy(color = it) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Grosor", fontSize = 12.sp, color = Muted, modifier = Modifier.width(60.dp))
            ThinSlider(d.stroke, 0.003f..0.06f, { vm.draft = vm.draft?.copy(stroke = it) }, Modifier.weight(1f))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilterChip(d.closed, { vm.draft = d.copy(closed = !d.closed) }, { Text("Cerrar") })
            Spacer(Modifier.width(8.dp))
            FilterChip(d.filled, { vm.draft = d.copy(filled = !d.filled, closed = d.closed || !d.filled) }, { Text("Relleno") })
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { vm.draft = d.copy(points = if (d.pencil) emptyList() else d.points.dropLast(1)) }) {
                Icon(Icons.AutoMirrored.Rounded.Undo, "Quitar último punto")
            }
            IconButton(onClick = { vm.draft = null }) { Icon(Icons.Rounded.Close, "Cancelar dibujo") }
            Pill("Listo", enabled = d.points.size > 1, onClick = vm::finishDrawing)
        }
    }
}

/** Deslizador fino. Solo toma el dedo si se mueve de costado, para no pelear con el desplazamiento. */
@Composable
fun ThinSlider(
    value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit,
    modifier: Modifier = Modifier, onFinished: () -> Unit = {},
) {
    val change by rememberUpdatedState(onChange)
    val finished by rememberUpdatedState(onFinished)
    val span = range.endInclusive - range.start
    Canvas(modifier.height(32.dp)
        .pointerInput(range) {
            detectTapGestures {
                change(range.start + (it.x / size.width).coerceIn(0f, 1f) * span)
                finished()
            }
        }
        .pointerInput(range) {
            fun go(x: Float) = change(range.start + (x / size.width).coerceIn(0f, 1f) * span)
            detectHorizontalDragGestures(
                onDragStart = { go(it.x) }, onDragEnd = { finished() }, onDragCancel = { finished() },
            ) { event, _ -> event.consume(); go(event.position.x) }
        }) {
        val pad = 8.dp.toPx()
        val x = pad + (size.width - pad * 2) * ((value - range.start) / span).coerceIn(0f, 1f)
        val y = size.height / 2
        drawLine(Surface3, Offset(pad, y), Offset(size.width - pad, y), 3.dp.toPx(), StrokeCap.Round)
        drawLine(Accent, Offset(pad, y), Offset(x, y), 3.dp.toPx(), StrokeCap.Round)
        drawCircle(Color.White, 7.dp.toPx(), Offset(x, y))
    }
}

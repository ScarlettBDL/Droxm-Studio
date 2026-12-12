package com.droxm.studio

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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val AccentBrush = Brush.horizontalGradient(listOf(Color(0xFF8B5CF6), Color(0xFFD946EF)))

private fun time(ms: Long) = "%02d:%02d.%d".format(ms / 60000, ms / 1000 % 60, ms / 100 % 10)

@Composable
fun Editor(vm: EditorViewModel) {
    BackHandler {
        when {
            vm.draft != null -> vm.draft = null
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

    var open by remember(vm.selected, vm.multi != null) { mutableStateOf<String?>(null) }
    val picker = rememberPickers(vm)

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        TopBar(vm)
        Preview(vm, Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp), onAdd = picker.media)
        if (vm.draft != null) {
            DrawingBar(vm)
        } else {
            Transport(vm)
            ProgressBar(vm, Modifier.padding(horizontal = 20.dp).fillMaxWidth().height(22.dp).testTag("progreso"))
            // Con un panel abierto la línea se achica para no quitarle lugar al video.
            Timeline(vm, Modifier.fillMaxWidth().height(if (open == null) 140.dp else 100.dp))
            Dock(vm, picker, open) { open = it }
        }
    }

    vm.exporting?.let { progress ->
        Busy("Exportando… $progress%", progress / 100f, vm::cancelExport)
    }
    vm.working?.let { text ->
        Busy(text, Regex("""(\d+)%""").find(text)?.groupValues?.get(1)?.toFloat()?.div(100), vm::cancelWork)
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
    val info = vm.info ?: return
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(4.dp, 4.dp, 12.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = vm::close) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Volver al inicio") }
        Box(Modifier.weight(1f)) {
            Column(Modifier.clip(RoundedCornerShape(8.dp)).clickable { menu = true }.padding(horizontal = 4.dp)) {
                Text(info.name, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${vm.project.ratio.label} · ${if (info.hd) "1080p" else "720p"} · ${spent(info.workMs)}",
                    color = Muted, fontSize = 11.sp)
            }
            DropdownMenu(menu, { menu = false }) {
                Ratio.entries.forEach { r ->
                    DropdownMenuItem({ Text("Formato ${r.label}") }, { menu = false; vm.setRatio(r) })
                }
                HorizontalDivider()
                DropdownMenuItem({ Text(if (vm.guides) "Ocultar guías" else "Mostrar guías") }, { menu = false; vm.guides = !vm.guides })
                DropdownMenuItem({ Text("Guardar cuadro como foto") }, { menu = false; vm.saveFrame() })
                DropdownMenuItem({ Text("Exportar en 720p") }, { menu = false; vm.setQuality(false) })
                DropdownMenuItem({ Text("Exportar en 1080p") }, { menu = false; vm.setQuality(true) })
            }
        }
        Pill("Exportar", enabled = vm.project.clips.isNotEmpty(), onClick = vm::export)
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
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("${time(vm.playhead)} / ${time(vm.project.durationMs)}", color = Muted, fontSize = 12.sp,
            modifier = Modifier.weight(1f).testTag("tiempo"))
        IconButton(onClick = vm::togglePlay) {
            Icon(if (vm.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Reproducir",
                Modifier.size(30.dp))
        }
        Row(Modifier.weight(1f), Arrangement.End) {
            IconButton(onClick = { if (vm.multi == null) vm.startMulti() else vm.endMulti() },
                enabled = vm.project.layers.isNotEmpty()) {
                Icon(Icons.Rounded.Checklist, "Seleccionar varias",
                    tint = if (vm.multi != null) Accent else LocalContentColor.current)
            }
            IconButton(onClick = vm::undo, enabled = vm.canUndo) { Icon(Icons.AutoMirrored.Rounded.Undo, "Deshacer") }
            IconButton(onClick = vm::redo, enabled = vm.canRedo) { Icon(Icons.AutoMirrored.Rounded.Redo, "Rehacer") }
        }
    }
}

/** Barra de progreso propia: salta donde se toca y sigue al dedo. */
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
        drawLine(Surface2, Offset(0f, y), Offset(size.width, y), 4.dp.toPx(), StrokeCap.Round)
        drawLine(Accent, Offset(0f, y), Offset(x, y), 4.dp.toPx(), StrokeCap.Round)
        drawCircle(Color.White, 7.dp.toPx(), Offset(x, y))
    }
}

/** Parte de abajo: una barra corta de herramientas, o el panel de la que se abrió. */
@Composable
private fun Dock(vm: EditorViewModel, picker: Pickers, open: String?, onOpen: (String?) -> Unit) {
    var writing by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)).background(Surface1)) {
        val title = open
        if (title != null) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                IconButton(onClick = { onOpen(null) }) { Icon(Icons.Rounded.Check, "Listo", tint = Accent) }
            }
            Column(Modifier.fillMaxWidth().height(184.dp).verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
                PanelContent(vm, title, picker, onWrite = { writing = true }) { onOpen(null) }
            }
        } else {
            val tools = toolsFor(vm)
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), Arrangement.SpaceEvenly) {
                tools.forEach { tool ->
                    ToolButton(tool.icon, tool.label) {
                        when (tool.label) {
                            "Medios" -> picker.media()
                            "Texto" -> writing = true
                            else -> onOpen(tool.label)
                        }
                    }
                }
            }
        }
    }

    if (writing) TextDialog("Texto nuevo", "", { writing = false }) { vm.addText(it); writing = false }
}

private class ToolItem(val label: String, val icon: ImageVector)

private fun toolsFor(vm: EditorViewModel): List<ToolItem> {
    val animate = ToolItem("Animar", Icons.Rounded.Animation)
    val style = ToolItem("Estilo", Icons.Rounded.Palette)
    val adjust = ToolItem("Ajustar", Icons.Rounded.Tune)
    val keys = ToolItem("Keyframes", Icons.Rounded.Diamond)
    val more = ToolItem("Más", Icons.Rounded.MoreHoriz)
    val layer = vm.selectedLayer
    val clip = vm.selectedClip
    return when {
        vm.multi != null -> listOf(animate, style, adjust, ToolItem("Unir", Icons.Rounded.Layers), more)
        clip != null -> listOfNotNull(
            if (clip.isImage) null else ToolItem("Velocidad", Icons.Rounded.Speed),
            ToolItem("Color", Icons.Rounded.AutoAwesome),
            ToolItem("Movimiento", Icons.Rounded.ZoomIn),
            ToolItem("Transición", Icons.Rounded.Compare), more)
        layer?.kind == Kind.AUDIO -> listOf(ToolItem("Volumen", Icons.Rounded.VolumeUp), ToolItem("Fundido", Icons.Rounded.GraphicEq), more)
        layer?.kind == Kind.SUBS -> listOf(ToolItem("Plantilla", Icons.Rounded.AutoAwesome),
            ToolItem("Palabras", Icons.Rounded.Edit), adjust, keys, more)
        layer != null -> listOf(style, animate, adjust, keys, more)
        else -> listOf(ToolItem("Medios", Icons.Rounded.AddPhotoAlternate), ToolItem("Texto", Icons.Rounded.TextFields),
            ToolItem("Subtítulos", Icons.Rounded.Subtitles), ToolItem("Elementos", Icons.Rounded.Category),
            ToolItem("Audio", Icons.Rounded.MusicNote))
    }
}

@Composable
fun ToolButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier.width(72.dp).clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(38.dp).clip(CircleShape).background(Surface2), Alignment.Center) {
            Icon(icon, null, Modifier.size(20.dp))
        }
        Spacer(Modifier.height(4.dp))
        Text(label, fontSize = 11.sp, color = Muted, maxLines = 1)
    }
}

class Pickers(val media: () -> Unit, val image: () -> Unit, val music: () -> Unit)

@Composable
private fun rememberPickers(vm: EditorViewModel): Pickers {
    // Selector de fotos y videos del sistema; en celulares sin él, abre el de archivos.
    val media = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) {
        if (it.isNotEmpty()) vm.addMedia(it)
    }
    val image = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(vm::addImage) }
    val music = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::addAudio) }
    return Pickers(
        { media.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
        { image.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
        { music.launch(arrayOf("audio/*")) },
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
        drawLine(Surface2, Offset(pad, y), Offset(size.width - pad, y), 3.dp.toPx(), StrokeCap.Round)
        drawLine(Accent, Offset(pad, y), Offset(x, y), 3.dp.toPx(), StrokeCap.Round)
        drawCircle(Color.White, 7.dp.toPx(), Offset(x, y))
    }
}

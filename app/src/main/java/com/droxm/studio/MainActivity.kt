package com.droxm.studio

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Bg = Color(0xFF0B0B10)
val Surface1 = Color(0xFF15151D)
val Surface2 = Color(0xFF23232F)
val Accent = Color(0xFF8B5CF6)
val Muted = Color(0xFF8E8EA0)

class MainActivity : ComponentActivity() {
    private val vm: EditorViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Accent, background = Bg, surface = Surface1, onPrimary = Color.White)) {
                Surface(Modifier.fillMaxSize(), color = Bg) { App(vm) }
            }
        }
    }

    override fun onResume() { super.onResume(); vm.resume() }
    override fun onPause() { vm.pause(); super.onPause() }
    override fun onUserInteraction() { super.onUserInteraction(); vm.touched() }
}

@Composable
private fun App(vm: EditorViewModel) {
    val context = LocalContext.current
    LaunchedEffect(vm.message) {
        vm.message?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show(); vm.message = null }
    }
    val id = vm.info?.id
    if (id == null) Home(vm) else key(id) { Editor(vm) }
}

@Composable
private fun Editor(vm: EditorViewModel) {
    BackHandler { if (vm.selected != null) vm.select(null) else vm.close() }
    val view = LocalView.current
    val busy = vm.exporting != null || vm.playing
    DisposableEffect(busy) {
        view.keepScreenOn = busy
        onDispose { view.keepScreenOn = false }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        TopBar(vm)
        Preview(vm, Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp))
        val total = vm.project.durationMs
        ProgressBar(vm, Modifier.padding(horizontal = 20.dp).fillMaxWidth().height(32.dp).testTag("progreso"))
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${time(vm.playhead)} / ${time(total)}", color = Muted, fontSize = 12.sp,
                modifier = Modifier.weight(1f).testTag("tiempo"))
            IconButton(onClick = vm::togglePlay, modifier = Modifier.clip(CircleShape).background(Surface2)) {
                Icon(if (vm.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Reproducir")
            }
            Row(Modifier.weight(1f), Arrangement.End) {
                IconButton(onClick = vm::undo, enabled = vm.canUndo) {
                    Icon(Icons.AutoMirrored.Rounded.Undo, "Deshacer")
                }
                IconButton(onClick = vm::redo, enabled = vm.canRedo) {
                    Icon(Icons.AutoMirrored.Rounded.Redo, "Rehacer")
                }
            }
        }
        Timeline(vm, Modifier.fillMaxWidth().height(150.dp))
        Column(Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)).background(Surface1)) {
            Tools(vm)
        }
    }

    vm.exporting?.let { progress ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Exportando… $progress%") },
            text = { LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { TextButton(onClick = vm::cancelExport) { Text("Cancelar") } },
        )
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
        drawCircle(Color.White, 8.dp.toPx(), Offset(x, y))
    }
}

private fun time(ms: Long) = "%02d:%02d.%d".format(ms / 60000, ms / 1000 % 60, ms / 100 % 10)

@Composable
private fun TopBar(vm: EditorViewModel) {
    val info = vm.info ?: return
    Row(Modifier.fillMaxWidth().padding(4.dp, 4.dp, 12.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = vm::close) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Volver al inicio") }
        Column(Modifier.weight(1f)) {
            Text(info.name, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${spent(info.workMs)} editando", color = Muted, fontSize = 11.sp)
        }
        var format by remember { mutableStateOf(false) }
        Box {
            TextButton(onClick = { format = true }) {
                Text("${vm.project.ratio.label} · ${if (info.hd) "1080p" else "720p"}", color = Color.White)
            }
            DropdownMenu(format, { format = false }) {
                Ratio.entries.forEach { r ->
                    DropdownMenuItem({ Text("Formato ${r.label}") }, { format = false; vm.setRatio(r) })
                }
                DropdownMenuItem({ Text("Exportar en 720p") }, { format = false; vm.setQuality(false) })
                DropdownMenuItem({ Text("Exportar en 1080p") }, { format = false; vm.setQuality(true) })
            }
        }
        Button(onClick = vm::export, enabled = vm.project.clips.isNotEmpty()) { Text("Exportar") }
    }
}

@Composable
private fun Tools(vm: EditorViewModel) {
    // Selector de fotos y videos del sistema; en celulares sin él, abre el de archivos.
    val media = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) {
        if (it.isNotEmpty()) vm.addMedia(it)
    }
    val image = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(vm::addImage) }
    val music = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::addAudio) }
    var textDialog by remember { mutableStateOf<String?>(null) }
    var editingText by remember { mutableStateOf(false) }

    val layer = vm.selectedLayer
    val clip = vm.selectedClip

    if (layer != null) LayerPanel(vm, layer)
    if (clip != null) ClipPanel(vm, clip)

    Row(Modifier.horizontalScroll(rememberScrollState()).padding(8.dp)) {
        if (layer == null && clip == null) {
            Tool(Icons.Rounded.AddPhotoAlternate, "Medios") { media.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
            Tool(Icons.Rounded.ContentCut, "Dividir", vm::split)
            Tool(Icons.Rounded.TextFields, "Texto") { editingText = false; textDialog = "" }
            Tool(Icons.Rounded.Image, "Imagen") { image.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            Tool(Icons.Rounded.CropSquare, "Cuadrado") { vm.addShape(Kind.RECT) }
            Tool(Icons.Rounded.RadioButtonUnchecked, "Círculo") { vm.addShape(Kind.CIRCLE) }
            Tool(Icons.Rounded.ChangeHistory, "Triángulo") { vm.addShape(Kind.TRIANGLE) }
            Tool(Icons.Rounded.StarOutline, "Estrella") { vm.addShape(Kind.STAR) }
            Tool(Icons.Rounded.MusicNote, "Audio") { music.launch(arrayOf("audio/*")) }
        } else {
            Tool(Icons.Rounded.Check, "Listo") { vm.select(null) }
            Tool(Icons.Rounded.ContentCut, "Dividir", vm::split)
            Tool(Icons.Rounded.Start, "Inicio acá") { vm.trim(true) }
            Tool(Icons.Rounded.KeyboardTab, "Fin acá") { vm.trim(false) }
            if (layer != null) Tool(Icons.Rounded.MoveDown, "Mover acá", vm::moveLayerHere)
            if (layer?.kind == Kind.TEXT) Tool(Icons.Rounded.Edit, "Editar") { editingText = true; textDialog = layer.text }
            if (clip != null) {
                Tool(Icons.AutoMirrored.Rounded.ArrowBack, "Antes") { vm.move(-1) }
                Tool(Icons.AutoMirrored.Rounded.ArrowForward, "Después") { vm.move(1) }
                if (!clip.isImage) Tool(Icons.Rounded.GraphicEq, "Sacar audio", vm::extractAudio)
            }
            if (layer != null && layer.kind != Kind.AUDIO) {
                Tool(Icons.Rounded.KeyboardArrowUp, "Al frente") { vm.raise(1) }
                Tool(Icons.Rounded.KeyboardArrowDown, "Atrás") { vm.raise(-1) }
            }
            Tool(Icons.Rounded.ContentCopy, "Duplicar", vm::duplicate)
            Tool(Icons.Rounded.Delete, "Borrar", vm::delete)
        }
    }

    textDialog?.let { value ->
        AlertDialog(
            onDismissRequest = { textDialog = null },
            title = { Text("Texto") },
            text = { OutlinedTextField(value, { textDialog = it }) },
            confirmButton = {
                TextButton(enabled = value.isNotBlank(), onClick = {
                    if (editingText) { vm.snapshot(); vm.editLayer { it.copy(text = value) } } else vm.addText(value)
                    textDialog = null
                }) { Text("Aceptar") }
            },
            dismissButton = { TextButton(onClick = { textDialog = null }) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun Tool(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier.width(72.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, label)
        Spacer(Modifier.height(4.dp))
        Text(label, fontSize = 11.sp, color = Muted, maxLines = 1)
    }
}


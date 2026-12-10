package com.droxm.studio

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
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
                Surface(Modifier.fillMaxSize(), color = Bg) { Editor(vm) }
            }
        }
    }
}

@Composable
private fun Editor(vm: EditorViewModel) {
    val context = LocalContext.current
    LaunchedEffect(vm.message) {
        vm.message?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show(); vm.message = null }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        TopBar(vm)
        Preview(vm, Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${time(vm.playhead)} / ${time(vm.project.durationMs)}", color = Muted, fontSize = 12.sp,
                modifier = Modifier.weight(1f))
            IconButton(onClick = { if (vm.project.clips.isNotEmpty()) vm.playing = !vm.playing },
                modifier = Modifier.clip(CircleShape).background(Surface2)) {
                Icon(if (vm.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Reproducir")
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                IconButton(onClick = vm::undo, enabled = vm.canUndo) {
                    Icon(Icons.AutoMirrored.Rounded.Undo, "Deshacer")
                }
            }
        }
        Timeline(vm, Modifier.fillMaxWidth().height(180.dp))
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

private fun time(ms: Long) = "%02d:%02d.%d".format(ms / 60000, ms / 1000 % 60, ms / 100 % 10)

@Composable
private fun TopBar(vm: EditorViewModel) {
    Row(Modifier.fillMaxWidth().padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Droxm Studio", fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.weight(1f))
        TextButton(onClick = {
            val all = Ratio.entries
            vm.setRatio(all[(vm.project.ratio.ordinal + 1) % all.size])
        }) { Text(vm.project.ratio.label, color = Color.White) }
        Button(onClick = vm::export, enabled = vm.project.clips.isNotEmpty()) { Text("Exportar") }
    }
}

@Composable
private fun Tools(vm: EditorViewModel) {
    val open = ActivityResultContracts.OpenDocument()
    val media = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        if (it.isNotEmpty()) vm.addMedia(it)
    }
    val image = rememberLauncherForActivityResult(open) { it?.let(vm::addImage) }
    val music = rememberLauncherForActivityResult(open) { it?.let(vm::addAudio) }
    var textDialog by remember { mutableStateOf<String?>(null) }
    var editingText by remember { mutableStateOf(false) }

    val layer = vm.selectedLayer
    val clip = vm.selectedClip

    if (layer != null) LayerSettings(vm, layer)

    Row(Modifier.horizontalScroll(rememberScrollState()).padding(8.dp)) {
        if (layer == null && clip == null) {
            Tool(Icons.Rounded.AddPhotoAlternate, "Medios") { media.launch(arrayOf("video/*", "image/*")) }
            Tool(Icons.Rounded.ContentCut, "Dividir", vm::split)
            Tool(Icons.Rounded.TextFields, "Texto") { editingText = false; textDialog = "" }
            Tool(Icons.Rounded.Image, "Imagen") { image.launch(arrayOf("image/*")) }
            Tool(Icons.Rounded.CropSquare, "Cuadrado") { vm.addShape(Kind.RECT) }
            Tool(Icons.Rounded.RadioButtonUnchecked, "Círculo") { vm.addShape(Kind.CIRCLE) }
            Tool(Icons.Rounded.MusicNote, "Audio") { music.launch(arrayOf("audio/*")) }
        } else {
            Tool(Icons.Rounded.Check, "Listo") { vm.selected = null }
            Tool(Icons.Rounded.ContentCut, "Dividir", vm::split)
            Tool(Icons.Rounded.Start, "Inicio acá") { vm.trim(true) }
            Tool(Icons.Rounded.KeyboardTab, "Fin acá") { vm.trim(false) }
            if (layer != null) Tool(Icons.Rounded.MoveDown, "Mover acá", vm::moveLayerHere)
            if (layer?.kind == Kind.TEXT) Tool(Icons.Rounded.Edit, "Editar") { editingText = true; textDialog = layer.text }
            if (clip != null) {
                Tool(Icons.AutoMirrored.Rounded.ArrowBack, "Antes") { vm.move(-1) }
                Tool(Icons.AutoMirrored.Rounded.ArrowForward, "Después") { vm.move(1) }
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

private val palette = listOf(0xFFFFFFFF, 0xFF000000, 0xFF8B5CF6, 0xFFEC4899, 0xFFEF4444,
    0xFFF59E0B, 0xFF10B981, 0xFF3B82F6).map { it.toInt() }

@Composable
private fun LayerSettings(vm: EditorViewModel, l: Layer) {
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
        if (l.kind == Kind.AUDIO) {
            Setting(vm, "Volumen", l.volume, 0f..1f) { v -> vm.editLayer { it.copy(volume = v) } }
            return@Column
        }
        Setting(vm, "Tamaño", l.scale.base, 0.1f..4f) { v -> vm.editLayer { it.copy(scale = it.scale.copy(base = v)) } }
        Setting(vm, "Rotación", l.rotation.base, -180f..180f) { v -> vm.editLayer { it.copy(rotation = it.rotation.copy(base = v)) } }
        Setting(vm, "Opacidad", l.alpha.base, 0f..1f) { v -> vm.editLayer { it.copy(alpha = it.alpha.copy(base = v)) } }
        if (l.kind != Kind.IMAGE) Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            palette.forEach { c ->
                Box(Modifier.size(28.dp).clip(CircleShape).background(Color(c))
                    .border(2.dp, if (l.color == c) Accent else Surface2, CircleShape)
                    .clickable { vm.snapshot(); vm.editLayer { it.copy(color = c) } })
            }
        }
    }
}

@Composable
private fun Setting(
    vm: EditorViewModel, label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit,
) {
    var dragging by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(34.dp)) {
        Text(label, fontSize = 12.sp, color = Muted, modifier = Modifier.width(72.dp))
        Slider(
            value = value.coerceIn(range),
            onValueChange = { if (!dragging) { vm.snapshot(); dragging = true }; onChange(it) },
            onValueChangeFinished = { dragging = false },
            valueRange = range,
        )
    }
}

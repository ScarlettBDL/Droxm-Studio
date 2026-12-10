package com.droxm.studio

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val palette = listOf(0xFFFFFFFF, 0xFF000000, 0xFF8B5CF6, 0xFFEC4899, 0xFFEF4444,
    0xFFF59E0B, 0xFF10B981, 0xFF3B82F6).map { it.toInt() }

@Composable
private fun Panel(tabs: List<String>, content: @Composable ColumnScope.(String) -> Unit) {
    var chosen by remember { mutableStateOf(tabs.first()) }
    val tab = if (chosen in tabs) chosen else tabs.first()
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
        Chips(tabs, tab, { it }) { chosen = it }
        Column(Modifier.height(112.dp).verticalScroll(rememberScrollState()).padding(top = 6.dp)) { content(tab) }
    }
}

@Composable
private fun <T> Chips(options: List<T>, selected: T?, label: (T) -> String, onPick: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 3.dp)) {
        options.forEach { option ->
            val on = option == selected
            Text(label(option), fontSize = 12.sp, color = if (on) Color.White else Muted,
                modifier = Modifier.padding(end = 6.dp).clip(RoundedCornerShape(50))
                    .background(if (on) Accent else Surface2)
                    .clickable { onPick(option) }
                    .padding(horizontal = 12.dp, vertical = 6.dp))
        }
    }
}

/** Deslizador que guarda un solo punto de deshacer por arrastre. */
@Composable
private fun Setting(
    vm: EditorViewModel, label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit,
) {
    var dragging by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(34.dp)) {
        Text(label, fontSize = 12.sp, color = Muted, modifier = Modifier.width(76.dp))
        Slider(
            value = value.coerceIn(range),
            onValueChange = { if (!dragging) { vm.playing = false; vm.snapshot(); dragging = true }; onChange(it) },
            onValueChangeFinished = { dragging = false },
            valueRange = range,
            modifier = Modifier.testTag(label),
        )
    }
}

@Composable
fun ClipPanel(vm: EditorViewModel, c: Clip) {
    val tabs = if (c.isImage) listOf("Filtro", "Ajustes", "Transición")
    else listOf("Velocidad", "Filtro", "Ajustes", "Transición")
    Panel(tabs) { tab ->
        when (tab) {
            "Velocidad" -> {
                Chips(listOf(0.25f, 0.5f, 1f, 1.5f, 2f, 4f), c.speed, { "${it}x".replace(".0x", "x") }, vm::setSpeed)
                Setting(vm, "Volumen", c.volume, 0f..1f) { v -> vm.editClip { it.copy(volume = v) } }
            }
            "Filtro" -> {
                Chips(Filter.entries, c.filter, { it.label }) { f -> vm.snapshot(); vm.editClip { it.copy(filter = f) } }
                TextButton(onClick = vm::colorToAll) { Text("Aplicar color a todos los clips") }
            }
            "Ajustes" -> {
                if (c.isImage) Setting(vm, "Duración", c.durMs / 1000f, 0.5f..15f) { v ->
                    vm.editClip { it.copy(durMs = (v * 1000).toLong()) }
                }
                Setting(vm, "Brillo", c.bright, -1f..1f) { v -> vm.editClip { it.copy(bright = v) } }
                Setting(vm, "Contraste", c.contrast, 0.5f..1.5f) { v -> vm.editClip { it.copy(contrast = v) } }
                Setting(vm, "Saturación", c.saturation, 0f..2f) { v -> vm.editClip { it.copy(saturation = v) } }
            }
            else -> {
                Text("Al entrar a este clip", fontSize = 12.sp, color = Muted)
                Chips(Transition.entries, c.transition, { it.label }) { t ->
                    vm.snapshot(); vm.editClip { it.copy(transition = t) }
                }
            }
        }
    }
}

@Composable
fun LayerPanel(vm: EditorViewModel, l: Layer) {
    if (l.kind == Kind.AUDIO) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Setting(vm, "Volumen", l.volume, 0f..1f) { v -> vm.editLayer { it.copy(volume = v) } }
        }
        return
    }
    Panel(listOf("Mover", "Keyframes", "Animación", "Estilo")) { tab ->
        val t = vm.localTime
        when (tab) {
            "Mover" -> {
                fun set(f: (Layer, Long) -> Layer) = vm.editLayer { f(it, vm.playhead - it.startMs) }
                Setting(vm, "Tamaño", l.scale.at(t), 0.1f..4f) { v -> set { it, at -> it.copy(scale = it.scale.with(at, v)) } }
                Setting(vm, "Rotación", l.rotation.at(t), -180f..180f) { v -> set { it, at -> it.copy(rotation = it.rotation.with(at, v)) } }
                Setting(vm, "Opacidad", l.alpha.at(t), 0f..1f) { v -> set { it, at -> it.copy(alpha = it.alpha.with(at, v)) } }
            }
            "Keyframes" -> {
                Row(Modifier.fillMaxWidth(), Arrangement.Center, Alignment.CenterVertically) {
                    IconButton(onClick = { vm.jumpKey(-1) }) { Icon(Icons.Rounded.SkipPrevious, "Keyframe anterior") }
                    Button(onClick = vm::toggleKey) {
                        Box(Modifier.size(9.dp).rotate(45f).background(Color.White))
                        Spacer(Modifier.width(10.dp))
                        Text(if (l.hasKey(t)) "Quitar" else "Agregar")
                    }
                    IconButton(onClick = { vm.jumpKey(1) }) { Icon(Icons.Rounded.SkipNext, "Keyframe siguiente") }
                }
                if (l.keyTimes.isEmpty()) {
                    Text("Agregá uno, movés el cursor y cambiás la capa: el resto se anima solo.",
                        fontSize = 12.sp, color = Muted)
                } else {
                    Chips(Ease.entries, l.easeAt(t), { it.label }, vm::setEase)
                    TextButton(onClick = vm::playLayer) { Text("Ver animación") }
                }
            }
            "Animación" -> {
                val anims = if (l.kind == Kind.TEXT) Anim.entries else Anim.entries - Anim.TYPE
                Text("Entrada", fontSize = 12.sp, color = Muted)
                Chips(anims, l.animIn, { it.label }) { a -> vm.setAnim(a, true) }
                Text("Salida", fontSize = 12.sp, color = Muted)
                Chips(anims, l.animOut, { it.label }) { a -> vm.setAnim(a, false) }
                TextButton(onClick = vm::playLayer) { Text("Ver la capa completa") }
            }
            else -> {
                Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), Arrangement.SpaceBetween) {
                    palette.forEach { c ->
                        Box(Modifier.size(28.dp).clip(CircleShape).background(Color(c))
                            .border(2.dp, if (l.color == c) Accent else Surface2, CircleShape)
                            .clickable { vm.snapshot(); vm.editLayer { it.copy(color = c) } })
                    }
                }
                val effects = if (l.kind == Kind.TEXT) Fx.entries else Fx.entries - Fx.BOX
                Chips(effects, l.fx, { it.label }) { f -> vm.snapshot(); vm.editLayer { it.copy(fx = f) } }
                if (l.kind == Kind.TEXT) Chips(Font.entries, l.font, { it.label }) { f ->
                    vm.snapshot(); vm.editLayer { it.copy(font = f) }
                }
                if (l.kind == Kind.IMAGE) Chips(Mask.entries, l.mask, { it.label }) { m ->
                    vm.snapshot(); vm.editLayer { it.copy(mask = m) }
                }
            }
        }
    }
}

package com.droxm.studio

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
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val palette = listOf(0xFFFFFFFF, 0xFF000000, 0xFF8B5CF6, 0xFFEC4899, 0xFFEF4444,
    0xFFFACC15, 0xFF10B981, 0xFF3B82F6).map { it.toInt() }

@Composable
fun Swatches(current: Int, onPick: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), Arrangement.SpaceBetween) {
        palette.forEach { c ->
            Box(Modifier.size(28.dp).clip(CircleShape).background(Color(c))
                .border(2.dp, if (current == c) Accent else Surface2, CircleShape)
                .clickable { onPick(c) })
        }
    }
}

/** Opciones en pastillas; las que no entran pasan al renglón siguiente. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Chips(
    options: List<T>, selected: T?, label: (T) -> String, modifier: Modifier = Modifier.fillMaxWidth(), onPick: (T) -> Unit,
) {
    FlowRow(modifier.padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { option ->
            val on = option == selected
            Text(label(option), fontSize = 12.sp, color = if (on) Color.Black else Muted,
                fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                modifier = Modifier.clip(RoundedCornerShape(50))
                    .background(if (on) Color(0xFFF2F2F7) else Surface2)
                    .clickable { onPick(option) }
                    .padding(horizontal = 12.dp, vertical = 6.dp))
        }
    }
}

@Composable
private fun Label(text: String) = Text(text, fontSize = 12.sp, color = Muted, modifier = Modifier.padding(top = 4.dp))

/** Deslizador que guarda un solo punto de deshacer por arrastre. */
@Composable
private fun Setting(
    vm: EditorViewModel, label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit,
) {
    var dragging by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(36.dp)) {
        Text(label, fontSize = 12.sp, color = Muted, modifier = Modifier.width(76.dp))
        ThinSlider(
            value, range,
            onChange = { if (!dragging) { vm.playing = false; vm.snapshot(); dragging = true }; onChange(it) },
            modifier = Modifier.weight(1f).testTag(label),
            onFinished = { dragging = false },
        )
        val shown = if (range.endInclusive <= 1.6f) "%d".format((value * 100).toInt()) else "%.1f".format(value)
        Text(shown, fontSize = 11.sp, color = Muted, textAlign = TextAlign.End, modifier = Modifier.width(38.dp))
    }
}

private class Action(val label: String, val icon: ImageVector, val run: () -> Unit)

/** Miniatura cuadrada con degradado y nombre, en cuadrícula de cuatro. */
@Composable
private fun <T> Cards(options: List<T>, selected: T?, label: (T) -> String, icon: (T) -> ImageVector, onPick: (T) -> Unit) {
    options.withIndex().chunked(4).forEach { row ->
        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), Arrangement.spacedBy(10.dp)) {
            row.forEach { (i, option) ->
                Column(Modifier.weight(1f).clickable { onPick(option) }, horizontalAlignment = Alignment.CenterHorizontally) {
                    val hue = i * 47f % 360
                    val shape = RoundedCornerShape(12.dp)
                    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(shape)
                        .background(Brush.linearGradient(listOf(Color.hsl(hue, 0.65f, 0.45f), Color.hsl((hue + 70) % 360, 0.6f, 0.22f))))
                        .then(if (option == selected) Modifier.border(2.dp, Accent2, shape) else Modifier),
                        Alignment.Center) { Icon(icon(option), null, tint = Color.White) }
                    Spacer(Modifier.height(4.dp))
                    Text(label(option), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun Actions(actions: List<Action>) = Cards(actions, null, { it.label }, { it.icon }) { it.run() }

/** Fila de lista con miniatura y botón violeta para añadir. */
@Composable
private fun Item(title: String, detail: String, icon: ImageVector, onAdd: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(12.dp)).background(Surface2)
        .clickable(onClick = onAdd).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(Surface3), Alignment.Center) { Icon(icon, null) }
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Text(title, fontSize = 13.sp)
            Text(detail, fontSize = 11.sp, color = Muted)
        }
        Box(Modifier.size(30.dp).clip(CircleShape).background(Accent), Alignment.Center) {
            Icon(Icons.Rounded.Add, "Añadir a la pista", Modifier.size(18.dp), tint = Color.White)
        }
    }
}

@Composable
private fun Big(label: String, main: Boolean = true, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(14.dp))
        .background(if (main) Accent else Surface2).clickable(onClick = onClick).padding(vertical = 12.dp), Alignment.Center) {
        Text(label, fontWeight = FontWeight.Bold, color = Color.White)
    }
}

@Composable
fun PanelContent(
    vm: EditorViewModel, title: String, picker: Pickers, onWrite: () -> Unit, onClose: () -> Unit,
) {
    when (title) {
        "Medios" -> MediaPanel(vm, picker, onClose)
        "Stickers" -> {
            var tab by remember { mutableStateOf("Formas") }
            Chips(listOf("Formas", "Emojis", "Míos"), tab, { it }) { tab = it }
            when (tab) {
                "Emojis" -> Chips(listOf("😀", "😂", "😍", "😎", "🔥", "✨", "❤️", "👍", "🎉", "💯", "👀", "💥"), null, { it }) { e ->
                    onClose(); vm.addText(e)
                }
                "Míos" -> Big("Importar imagen") { onClose(); picker.image() }
                else -> Actions(listOf(
                    Action("Cuadrado", Icons.Rounded.CropSquare) { onClose(); vm.addShape(Kind.RECT) },
                    Action("Círculo", Icons.Rounded.RadioButtonUnchecked) { onClose(); vm.addShape(Kind.CIRCLE) },
                    Action("Triángulo", Icons.Rounded.ChangeHistory) { onClose(); vm.addShape(Kind.TRIANGLE) },
                    Action("Estrella", Icons.Rounded.StarOutline) { onClose(); vm.addShape(Kind.STAR) },
                    Action("Corazón", Icons.Rounded.FavoriteBorder) { onClose(); vm.addShape(Kind.HEART) },
                    Action("Flecha", Icons.AutoMirrored.Rounded.ArrowForward) { onClose(); vm.addShape(Kind.ARROW) },
                ))
            }
        }
        "Vectores" -> Actions(listOf(
            Action("Lápiz", Icons.Rounded.Draw) { onClose(); vm.startDrawing(true) },
            Action("Puntos", Icons.Rounded.Polyline) { onClose(); vm.startDrawing(false) },
        ))
        "Formato" -> Ratio.entries.forEach { r -> Big(r.label, r == vm.project.ratio) { vm.setRatio(r); onClose() } }
        "Exportar" -> {
            val quality = if (vm.info?.uhd == true) 2 else if (vm.info?.hd != false) 1 else 0
            Chips(listOf(0, 1, 2), quality, { listOf("720p", "1080p", "4K")[it] }) { vm.setQuality(it >= 1, it == 2) }
            Big("Exportar video") { onClose(); vm.export() }
            Big("Exportar GIF (hasta 15 s)", false) { onClose(); vm.export(gif = true) }
            Big("Guardar fotograma", false) { onClose(); vm.saveFrame() }
        }
        "Audio" -> AudioPanel(vm, picker, onClose)
        "Efectos" -> EffectsPanel(vm)
        "3D" -> ThreeDPanel(vm)
        "FX" -> FxPanel(vm)
        "Cámara" -> vm.selectedLayer?.takeIf { it.kind == Kind.CAMERA }?.let { CameraPanel(vm, it) }
        "Intensidad" -> vm.selectedLayer?.let { l ->
            Setting(vm, "Intensidad", l.amount, 0.1f..1f) { v -> vm.editLayer { it.copy(amount = v) } }
            if (l.videoFx.group == "3D") Setting(vm, "Rapidez", l.rate, 0.2f..3f) { v -> vm.editLayer { it.copy(rate = v) } }
            Label("Cambiar efecto")
            Chips(VideoFx.entries, l.videoFx, { it.label }) { f -> vm.apply { it.copy(videoFx = f) } }
        }
        "Capas" -> LayersPanel(vm)
        "Fondos" -> {
        BackdropPicker(vm, onClose)
        Label("Lisos")
        Actions(listOf(
            "Negro" to (0xFF000000 to 0xFF000000), "Blanco" to (0xFFFFFFFF to 0xFFFFFFFF),
            "Violeta" to (0xFF4C1D95 to 0xFFD946EF), "Atardecer" to (0xFF35266E to 0xFFE08A52),
            "Océano" to (0xFF0F172A to 0xFF0E7490), "Croma" to (0xFF00B140 to 0xFF00B140),
        ).map { (name, c) ->
            Action(name, Icons.Rounded.Wallpaper) { onClose(); vm.addBackground(c.first.toInt(), c.second.toInt()) }
        })
        }
        "Subtítulos" -> NewSubtitles(vm, onClose)
        "Plantilla" -> vm.selectedLayer?.let { SubtitleStyle(vm, it) }
        "Palabras" -> vm.selectedLayer?.let { WordEditor(vm, it) }
        "Estilo" -> Style(vm)
        "Curvas" -> vm.selectedLayer?.let { Keyframes(vm, it) }
        "Volumen" -> {
            vm.selectedLayer?.let { l -> Setting(vm, "Volumen", l.volume, 0f..1f) { v -> vm.editLayer { it.copy(volume = v) } } }
            vm.selectedLayer?.takeIf { it.kind == Kind.AUDIO }?.let { l ->
                val t = vm.localTime
                Setting(vm, "En el tiempo", l.gain.at(t), 0f..2f) { v -> vm.editLayer { it.copy(gain = it.gain.with((vm.playhead - it.startMs).coerceIn(0, it.durMs), v)) } }
                Big(if (l.gain.keyAt(t) != null) "Quitar punto de volumen" else "Poner punto de volumen", false) {
                    vm.apply { val at = (vm.playhead - it.startMs).coerceIn(0, it.durMs)
                        it.copy(gain = if (it.gain.keyAt(at) != null) it.gain.removeKey(at) else it.gain.addKey(at)) }
                }
            }
            vm.selectedClip?.let { c -> Setting(vm, "Volumen", c.volume, 0f..1f) { v -> vm.editClip { it.copy(volume = v) } } }
        }
        "Fundido" -> vm.selectedLayer?.let { l ->
            Setting(vm, "Al empezar", l.fadeInMs / 1000f, 0f..5f) { v -> vm.editLayer { it.copy(fadeInMs = (v * 1000).toLong()) } }
            Setting(vm, "Al terminar", l.fadeOutMs / 1000f, 0f..5f) { v -> vm.editLayer { it.copy(fadeOutMs = (v * 1000).toLong()) } }
        }
        "Animación" -> {
            val c = vm.selectedClip
            if (c == null) Animations(vm)
            else Cards(Motion.entries, c.motion, { it.label }, { Icons.Rounded.Animation }) { m ->
                vm.snapshot(); vm.editClip { it.copy(motion = m) }
            }
        }
        "Transformar" -> {
            val c = vm.selectedClip
            if (c == null) Adjust(vm)
            else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Girar 90°") { vm.snapshot(); vm.editClip { it.copy(turn = (it.turn + 1) % 4) } }
                Pill(if (c.mirror) "Espejo ✓" else "Espejo") { vm.snapshot(); vm.editClip { it.copy(mirror = !it.mirror) } }
            }
        }
        "Velocidad" -> vm.selectedClip?.let { c ->
            Chips(listOf(0.25f, 0.5f, 1f, 1.5f, 2f, 4f), c.speed, { "${it}x".replace(".0x", "x") }, onPick = vm::setSpeed)
        }
        "Filtros" -> vm.selectedClip?.let { ClipFilters(vm, it) }
        "Ajustes" -> vm.selectedClip?.let { ClipAdjust(vm, it) }
        "Transición" -> vm.selectedClip?.let { c ->
            Label("Al entrar a este clip")
            Cards(Transition.entries, c.transition, { it.label }, { Icons.Rounded.Compare }) { t ->
                vm.snapshot(); vm.editClip { it.copy(transition = t) }
            }
            if (c.transition != Transition.NONE)
                Setting(vm, "Largo", c.transMs / 1000f, 0.1f..2f) { v -> vm.editClip { it.copy(transMs = (v * 1000).toLong()) } }
            TextButton(onClick = vm::transitionToAll) { Text("Aplicar a todos los cortes") }
            if (c.isImage) Setting(vm, "Duración", c.durMs / 1000f, 0.5f..15f) { v ->
                vm.editClip { it.copy(durMs = (v * 1000).toLong()) }
            }
        }
        "Agrupar" -> {
            Text("Las capas unidas se mueven, animan y duran como una sola.", fontSize = 12.sp, color = Muted)
            Spacer(Modifier.height(10.dp))
            Pill("Unir ${vm.targets.size} capas", enabled = vm.targets.size > 1) { vm.group() }
        }
        "Croma" -> vm.selectedLayer?.let { l ->
            Label("Color que se vuelve transparente")
            val colors = listOf(0 to "Nada", 0xFF00B140.toInt() to "Verde", 0xFF0047FF.toInt() to "Azul", 0xFFFF00FF.toInt() to "Magenta")
            Chips(colors, colors.find { it.first == l.chroma }, { it.second }) { (c, _) -> vm.apply { it.copy(chroma = c) } }
        }
        "IA" -> McpPanel(vm)
        "Más" -> More(vm, onWrite, onClose)
    }
}

@Composable
private fun ClipFilters(vm: EditorViewModel, c: Clip) {
    Cards(Filter.entries, c.filter, { it.label }, { Icons.Rounded.FilterVintage }) { f ->
        vm.snapshot(); vm.editClip { it.copy(filter = f) }
    }
    if (c.filter != Filter.NONE) Setting(vm, "Intensidad", c.filterAmount, 0f..1f) { v -> vm.editClip { it.copy(filterAmount = v) } }
    TextButton(onClick = vm::colorToAll) { Text("Aplicar a todos los clips") }
}

@Composable
private fun ClipAdjust(vm: EditorViewModel, c: Clip) {
    Setting(vm, "Brillo", c.bright, -1f..1f) { v -> vm.editClip { it.copy(bright = v) } }
    Setting(vm, "Contraste", c.contrast, 0.5f..1.5f) { v -> vm.editClip { it.copy(contrast = v) } }
    Setting(vm, "Saturación", c.saturation, 0f..2f) { v -> vm.editClip { it.copy(saturation = v) } }
    Setting(vm, "Exposición", c.exposure, -1f..1f) { v -> vm.editClip { it.copy(exposure = v) } }
    Setting(vm, "Temperatura", c.temp, -1f..1f) { v -> vm.editClip { it.copy(temp = v) } }
    Setting(vm, "Tinte", c.tint, -1f..1f) { v -> vm.editClip { it.copy(tint = v) } }
    Row {
        TextButton(onClick = vm::colorToAll) { Text("Aplicar a todos") }
        TextButton(onClick = vm::resetColor) { Text("Restablecer") }
    }
}

@Composable
private fun Hint(vm: EditorViewModel): Boolean {
    if (vm.targets.isNotEmpty()) return false
    Text("Tocá las capas en la línea de tiempo para marcarlas.", fontSize = 13.sp, color = Muted)
    TextButton(onClick = vm::selectAll) { Text("Marcar todas") }
    return true
}

@Composable
private fun Style(vm: EditorViewModel) {
    if (Hint(vm)) return
    val list = vm.targets
    val l = list.first()
    var editing by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val pickFont = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { it?.let(vm::importFont) }
    if (vm.multi == null && l.kind == Kind.TEXT) TextButton(onClick = { editing = true }) {
        Icon(Icons.Rounded.Edit, null, Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text("Editar texto")
    }
    if (vm.multi == null && l.kind == Kind.PATH) {
        TextButton(onClick = vm::editPoints) { Text("Editar puntos") }
        Setting(vm, "Grosor", l.stroke, 0.003f..0.06f) { v -> vm.editLayer { it.copy(stroke = v) } }
    }
    if (list.all { it.kind == Kind.TEXT }) {
        Label("Estilos rápidos")
        val presets = listOf<Pair<String, (Layer) -> Layer>>(
            "Título" to { it.copy(font = Font.COND, fx = Fx.SHADOW, color = 0xFFFFFFFF.toInt()) },
            "Neón" to { it.copy(font = Font.SANS, fx = Fx.GLOW, color = 0xFF22D3EE.toInt()) },
            "Meme" to { it.copy(font = Font.COND, fx = Fx.OUTLINE, color = 0xFFFFFFFF.toInt()) },
            "Cartel" to { it.copy(font = Font.SANS, fx = Fx.BOX, color = 0xFFFACC15.toInt()) },
            "Elegante" to { it.copy(font = Font.SERIF, fx = Fx.SHADOW, color = 0xFFF5E6C8.toInt()) },
        )
        Chips(presets, null, { it.first }) { (_, f) -> vm.apply(f) }
    }
    Swatches(l.color) { c -> vm.apply { it.copy(color = c) } }
    val textual = list.any { it.kind == Kind.TEXT || it.kind == Kind.SUBS }
    if (list.none { it.kind == Kind.GROUP || it.kind == Kind.SUBS }) {
        Label("Efecto")
        Chips(if (list.all { it.kind == Kind.TEXT }) Fx.entries else Fx.entries - Fx.BOX, l.fx, { it.label }) { f ->
            vm.apply { it.copy(fx = f) }
        }
    }
    if (textual) {
        Label("Letra")
        Chips(Font.entries, l.font.takeIf { l.fontUri.isEmpty() }, { it.label }) { f -> vm.apply { it.copy(font = f, fontUri = "") } }
        val own = remember(l.fontUri) { fontsDir(context).listFiles().orEmpty().sortedBy { it.name } }
        if (own.isNotEmpty()) Chips(own.toList(), own.find { it.absolutePath == l.fontUri }, { it.nameWithoutExtension }) { f ->
            vm.apply { it.copy(fontUri = f.absolutePath) }
        }
        TextButton(onClick = { pickFont.launch(arrayOf("font/*", "application/octet-stream", "application/x-font-ttf")) }) {
            Text("Importar fuente (TTF u OTF)")
        }
        Label("Alineación")
        Chips(Align.entries, l.align, { it.label }) { a -> vm.apply { it.copy(align = a) } }
        Label("Animar el texto")
        Chips(TextAnim.entries, l.textAnim, { it.label }) { a -> vm.apply { it.copy(textAnim = a) } }
        Setting(vm, "Espaciado", l.tracking, -0.1f..0.5f) { v -> vm.editLayer { it.copy(tracking = v) } }
        TextButton(onClick = { vm.apply { fitText(it, vm.project, vm.renderer, 0.85f) } }) { Text("Ajustar al ancho") }
    }
    if (list.any { it.kind == Kind.IMAGE || it.kind == Kind.VIDEO }) {
        Label("Máscara")
        Chips(Mask.entries, l.mask, { it.label }) { m -> vm.apply { it.copy(mask = m) } }
    }
    if (editing) TextDialog("Texto", l.text, { editing = false }) { v -> vm.apply { it.copy(text = v) }; editing = false }
}

@Composable
private fun Animations(vm: EditorViewModel) {
    if (Hint(vm)) return
    val l = vm.targets.first()
    val anims = if (vm.targets.all { it.kind == Kind.TEXT }) Anim.entries else Anim.entries - Anim.TYPE
    Label("Entrada")
    Cards(anims, l.animIn, { it.label }, { Icons.Rounded.Animation }) { a -> vm.setAnim(a, true) }
    Label("Salida")
    Chips(anims, l.animOut, { it.label }) { a -> vm.setAnim(a, false) }
    TextButton(onClick = vm::playLayer) { Text("Ver completa") }
}

/** Efectos apilables de las capas marcadas, con sus parámetros animables, la mezcla y la máscara. */
@Composable
private fun FxPanel(vm: EditorViewModel) {
    if (Hint(vm)) return
    val l = vm.targets.first()
    val local = (vm.playhead - l.startMs).coerceIn(0, l.durMs)
    fun change(index: Int, f: (Effect, Long) -> Effect) = vm.editLayer { layer ->
        val at = (vm.playhead - layer.startMs).coerceIn(0, layer.durMs)
        layer.copy(effects = layer.effects.mapIndexed { i, e -> if (i == index) f(e, at) else e })
    }
    l.effects.forEachIndexed { index, e ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(e.type.label, Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 13.sp)
            val keyed = e.params.values.any { it.keyAt(local) != null }
            TextButton(onClick = {
                vm.snapshot()
                change(index) { it2, at -> it2.copy(params = it2.params.mapValues { p -> if (keyed) p.value.removeKey(at) else p.value.addKey(at) }) }
            }) { Text(if (keyed) "Quitar punto" else "Punto") }
            TextButton(onClick = { vm.apply { it.copy(effects = it.effects.filterIndexed { i, _ -> i != index }) } }) { Text("Quitar") }
        }
        e.type.params.forEach { p ->
            Setting(vm, p.label, e.at(p.key, local), p.min..p.max) { v -> change(index) { it2, at -> it2.with(p.key, it2.prop(p.key).with(at, v)) } }
        }
        if (e.type.color != null) Chips((FX_COLORS.map { it.second } + e.type.color!!).distinct(), e.color, { c -> FX_COLORS.find { it.second == c }?.first ?: "Otro" }) { c ->
            vm.snapshot(); change(index) { it2, _ -> it2.copy(color = c) }
        }
        if (e.type.color2 != null) {
            Label("Segundo color")
            Chips((FX_COLORS.map { it.second } + e.type.color2!!).distinct(), e.color2, { c -> FX_COLORS.find { it.second == c }?.first ?: "Otro" }) { c ->
                vm.snapshot(); change(index) { it2, _ -> it2.copy(color2 = c) }
            }
        }
        if (e.type == FxType.SQUEEZE) {
            val voices = vm.project.layers.filter { it.kind == Kind.AUDIO }
            Label("Moverse con una voz")
            Chips(listOf(0L) + voices.map { it.id }, e.source, { id -> if (id == 0L) "Solo" else "Audio ${voices.indexOfFirst { it.id == id } + 1}" }) { id ->
                vm.snapshot(); change(index) { it2, _ -> it2.copy(source = id) }
            }
        }
    }
    Label("Mezcla con lo de abajo")
    Chips(Blend.entries, l.blend, { it.label }) { b -> vm.apply { it.copy(blend = b) } }
    val shapes = vm.project.layers.filter { it.id != l.id && it.kind !in listOf(Kind.AUDIO, Kind.FX, Kind.CAMERA) }
    if (shapes.isNotEmpty()) {
        Label("Verse solo dentro de")
        Chips(listOf(0L) + shapes.map { it.id }, l.matte, { id -> shapes.find { it.id == id }?.title()?.take(16) ?: "Nada" }) { id ->
            vm.apply { it.copy(matte = id) }
        }
    }
    FxType.entries.filter { !it.backdrop || l.kind == Kind.BACKDROP }.groupBy { it.group }.forEach { (group, types) ->
        Label("Añadir: $group")
        Chips(types, null, { it.label }) { type -> vm.apply { it.copy(effects = it.effects + type.new()) } }
    }
}

private val FX_COLORS = listOf("Blanco" to -1, "Negro" to 0xFF000000.toInt(), "Violeta" to 0xFF8B5CF6.toInt(),
    "Rosa" to 0xFFEC4899.toInt(), "Celeste" to 0xFF22D3EE.toInt(), "Verde" to 0xFF22C55E.toInt(), "Amarillo" to 0xFFFACC15.toInt(),
    "Rojo" to 0xFFEF4444.toInt(), "Azul" to 0xFF1D4ED8.toInt(), "Noche" to 0xFF0B0B18.toInt())

/** Cámara libre: se mueve con los deslizadores o arrastrando y pellizcando la vista previa. */
@Composable
private fun CameraPanel(vm: EditorViewModel, l: Layer) {
    val t = vm.localTime
    fun set(f: (Layer, Long) -> Layer) = vm.editLayer { f(it, (vm.playhead - it.startMs).coerceIn(0, it.durMs)) }
    Text("Arrastrá y pellizcá la vista previa. Para animar, poné un punto, mové el cursor y mové la cámara.",
        fontSize = 12.sp, color = Muted)
    Big(if (l.hasKey(t)) "Quitar punto de este momento" else "Poner punto de animación") { vm.toggleKey() }
    Setting(vm, "Zoom", l.scale.at(t), 0.3f..4f) { v -> set { it, at -> it.copy(scale = it.scale.with(at, v)) } }
    Setting(vm, "Mirar ↔", l.x.at(t), -0.5f..1.5f) { v -> set { it, at -> it.copy(x = it.x.with(at, v)) } }
    Setting(vm, "Mirar ↕", l.y.at(t), -0.5f..1.5f) { v -> set { it, at -> it.copy(y = it.y.with(at, v)) } }
    Setting(vm, "Girar", l.rotation.at(t), -180f..180f) { v -> set { it, at -> it.copy(rotation = it.rotation.with(at, v)) } }
    Setting(vm, "Inclinar ↕", l.tiltX.at(t), -45f..45f) { v -> set { it, at -> it.copy(tiltX = it.tiltX.with(at, v)) } }
    Setting(vm, "Inclinar ↔", l.tiltY.at(t), -45f..45f) { v -> set { it, at -> it.copy(tiltY = it.tiltY.with(at, v)) } }
    Label("Cada capa tiene su profundidad en el botón 3D: las lejanas se mueven menos.")
}

/** Inclinación, volumen y animaciones 3D de las capas marcadas o del video elegido. */
@Composable
private fun ThreeDPanel(vm: EditorViewModel) {
    val c = vm.selectedClip
    if (c != null) {
        Setting(vm, "Inclinar ↕", c.tiltX, -60f..60f) { v -> vm.editClip { it.copy(tiltX = v) } }
        Setting(vm, "Inclinar ↔", c.tiltY, -60f..60f) { v -> vm.editClip { it.copy(tiltY = v) } }
        Big("Quitar inclinación", false) { vm.snapshot(); vm.editClip { it.copy(tiltX = 0f, tiltY = 0f) } }
        Label("Efectos 3D animados (se configuran en Intensidad)")
        Cards(VideoFx.entries.filter { it.group == "3D" }, null, { it.label }, { Icons.Rounded.ViewInAr }) { vm.addFx(it) }
        return
    }
    if (Hint(vm)) return
    val first = vm.targets.first()
    val t = (vm.playhead - first.startMs).coerceIn(0, first.durMs)
    fun set(f: (Layer, Long) -> Layer) = vm.editLayer { f(it, (vm.playhead - it.startMs).coerceIn(0, it.durMs)) }
    Setting(vm, "Inclinar ↕", first.tiltX.at(t), -75f..75f) { v -> set { it, at -> it.copy(tiltX = it.tiltX.with(at, v)) } }
    Setting(vm, "Inclinar ↔", first.tiltY.at(t), -75f..75f) { v -> set { it, at -> it.copy(tiltY = it.tiltY.with(at, v)) } }
    Setting(vm, "Grosor", first.depth, 0f..1f) { v -> set { it, _ -> it.copy(depth = v) } }
    if (first.depth > 0f) {
        Label("Color del canto")
        Chips(DEPTH_COLORS.map { it.second }, first.depthColor, { color -> DEPTH_COLORS.first { it.second == color }.first }) { color ->
            vm.apply { it.copy(depthColor = color) }
        }
    }
    Label("Movimiento 3D")
    Chips(Spin.entries, first.spin, { it.label }) { s -> vm.apply { it.copy(spin = s) } }
    if (first.spin == Spin.SWING || first.spin == Spin.FLOAT)
        Setting(vm, "Cuánto", first.spinAmount, 0.1f..1f) { v -> set { it, _ -> it.copy(spinAmount = v) } }
    if (first.spin != Spin.NONE) Setting(vm, "Rapidez", first.rate, 0.2f..3f) { v -> set { it, _ -> it.copy(rate = v) } }
    Label("Con la cámara libre")
    Setting(vm, "Distancia", first.z, -0.5f..3f) { v -> set { it, _ -> it.copy(z = v) } }
    Chips(listOf(false, true), first.pinned, { if (it) "Fija a la pantalla" else "La mueve la cámara" }) { p -> vm.apply { it.copy(pinned = p) } }
    Big("Quitar 3D", false) {
        vm.apply { it.copy(tiltX = Prop(0f), tiltY = Prop(0f), depth = 0f, spin = Spin.NONE) }
    }
}

private val DEPTH_COLORS = listOf(
    "Automático" to 0, "Negro" to 0xFF000000.toInt(), "Blanco" to 0xFFFFFFFF.toInt(),
    "Violeta" to 0xFF5B3FD6.toInt(), "Rosa" to 0xFFD9368B.toInt(), "Oro" to 0xFFB8860B.toInt())

/** Tamaño, giro y opacidad. Con varias marcadas se aplica a todas. */
@Composable
private fun Adjust(vm: EditorViewModel) {
    if (Hint(vm)) return
    val first = vm.targets.first()
    val t = (vm.playhead - first.startMs).coerceIn(0, first.durMs)
    fun set(f: (Layer, Long) -> Layer) = vm.editLayer { f(it, (vm.playhead - it.startMs).coerceIn(0, it.durMs)) }
    Setting(vm, "Tamaño", first.scale.at(t), 0.1f..4f) { v -> set { it, at -> it.copy(scale = it.scale.with(at, v)) } }
    Setting(vm, "Rotación", first.rotation.at(t), -180f..180f) { v -> set { it, at -> it.copy(rotation = it.rotation.with(at, v)) } }
    Setting(vm, "Opacidad", first.alpha.at(t), 0f..1f) { v -> set { it, at -> it.copy(alpha = it.alpha.with(at, v)) } }
    Setting(vm, "Posición X", first.x.at(t), -0.5f..1.5f) { v -> set { it, at -> it.copy(x = it.x.with(at, v)) } }
    Setting(vm, "Posición Y", first.y.at(t), -0.5f..1.5f) { v -> set { it, at -> it.copy(y = it.y.with(at, v)) } }
}

@Composable
private fun Keyframes(vm: EditorViewModel, l: Layer) {
    val t = vm.localTime
    val here = l.hasKey(t)
    Row(Modifier.fillMaxWidth(), Arrangement.Center, Alignment.CenterVertically) {
        IconButton(onClick = { vm.jumpKey(-1) }) { Icon(Icons.Rounded.SkipPrevious, "Keyframe anterior") }
        Pill(if (here) "◆ Quitar este" else "◆ Agregar", onClick = vm::toggleKey)
        IconButton(onClick = { vm.jumpKey(1) }) { Icon(Icons.Rounded.SkipNext, "Keyframe siguiente") }
    }
    if (l.keyTimes.isEmpty()) {
        Text("Agregá uno, mové el cursor y cambiá la capa: el resto se anima solo.", fontSize = 12.sp, color = Muted)
        return
    }
    // Cada keyframe se puede visitar o borrar.
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        l.keyTimes.forEach { k ->
            Row(Modifier.padding(end = 6.dp).clip(RoundedCornerShape(50)).background(Surface2)
                .clickable { vm.seekKey(k) }.padding(start = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(7.dp).rotate(45f).background(Accent))
                Text("  %.1fs".format(k / 1000f), fontSize = 12.sp)
                Icon(Icons.Rounded.Close, "Quitar keyframe",
                    Modifier.clickable { vm.removeKeyAt(k) }.padding(7.dp).size(14.dp))
            }
        }
        TextButton(onClick = vm::removeAllKeys) { Text("Quitar todos") }
    }
    Label("Curva del tramo donde está el cursor")
    val ease = l.easeAt(t)
    // La curva propia va al lado de las opciones para verla sin desplazar.
    Row(verticalAlignment = Alignment.Top) {
        if (ease == Ease.CUSTOM) {
            CurveEditor(vm, l)
            Spacer(Modifier.width(10.dp))
        }
        Chips(Ease.entries, ease, { it.label }, Modifier.weight(1f)) { vm.setEase(it) }
    }
    TextButton(onClick = vm::playLayer) { Text("Ver animación") }
}

/** Curva Bézier con dos manijas, como en Alight Motion. */
@Composable
private fun CurveEditor(vm: EditorViewModel, l: Layer) {
    val t = vm.localTime
    val bezier = l.segmentAt(t)?.bezier ?: Bezier()
    val current by rememberUpdatedState(bezier)
    Canvas(Modifier.size(128.dp).testTag("curva").clip(RoundedCornerShape(10.dp)).background(Surface2)
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                val pad = size.width * 0.15f
                val side = size.width - pad * 2
                fun toValue(p: Offset) = Offset(((p.x - pad) / side).coerceIn(0f, 1f), (1 - (p.y - pad) / side).coerceIn(-0.2f, 1.2f))
                val start = toValue(down.position)
                val first = (start - Offset(current.x1, current.y1)).getDistance() <=
                    (start - Offset(current.x2, current.y2)).getDistance()
                vm.snapshot()
                var b = current
                fun move(p: Offset) {
                    val v = toValue(p)
                    b = if (first) b.copy(x1 = v.x, y1 = v.y) else b.copy(x2 = v.x, y2 = v.y)
                    vm.dragCurve(b)
                }
                move(down.position)
                drag(down.id) { move(it.position); it.consume() }
            }
        }) {
        val pad = size.width * 0.15f
        val side = size.width - pad * 2
        fun at(x: Float, y: Float) = Offset(pad + x * side, pad + (1 - y) * side)
        val a = at(bezier.x1, bezier.y1)
        val b = at(bezier.x2, bezier.y2)
        val path = Path().apply {
            moveTo(pad, pad + side)
            cubicTo(a.x, a.y, b.x, b.y, pad + side, pad)
        }
        drawLine(Muted, at(0f, 0f), a, 2f)
        drawLine(Muted, at(1f, 1f), b, 2f)
        drawPath(path, Color.White, style = Stroke(3.dp.toPx()))
        drawCircle(Accent, 8.dp.toPx(), a)
        drawCircle(Color(0xFFD946EF), 8.dp.toPx(), b)
    }
}

@Composable
private fun More(vm: EditorViewModel, onWrite: () -> Unit, onClose: () -> Unit) {
    val layer = vm.selectedLayer
    val clip = vm.selectedClip
    val actions = mutableListOf<Action>()
    if (vm.multi != null) {
        actions += Action("Todas", Icons.Rounded.SelectAll, vm::selectAll)
        actions += Action("Mismo inicio", Icons.Rounded.AlignHorizontalLeft, vm::sameStart)
        actions += Action("Igual largo", Icons.Rounded.Straighten, vm::sameDuration)
        actions += Action("Escalonar", Icons.Rounded.Stairs, vm::stagger)
    } else {
        actions += Action("Inicio acá", Icons.Rounded.Start) { vm.trim(true) }
        actions += Action("Fin acá", Icons.Rounded.KeyboardTab) { vm.trim(false) }
        if (layer != null) actions += Action("Mover acá", Icons.Rounded.MoveDown, vm::moveLayerHere)
        if (layer != null && layer.kind != Kind.AUDIO) {
            actions += Action("Al frente", Icons.Rounded.FlipToFront) { vm.raise(1) }
            actions += Action("Atrás", Icons.Rounded.FlipToBack) { vm.raise(-1) }
        }
        if (layer?.kind == Kind.AUDIO) {
            actions += Action("Quitar ruido", Icons.Rounded.NoiseAware) { onClose(); vm.reduceNoise() }
            actions += Action("Ritmo", Icons.Rounded.Timeline) { onClose(); vm.detectBeats() }
        }
        if (layer?.kind == Kind.GROUP) actions += Action("Separar", Icons.Rounded.LayersClear) { onClose(); vm.ungroup() }
        if (clip != null) {
            if (!clip.isImage) actions += Action("Congelar", Icons.Rounded.AcUnit) { vm.freeze() }
            actions += Action("Antes", Icons.AutoMirrored.Rounded.ArrowBack) { vm.move(-1) }
            actions += Action("Después", Icons.AutoMirrored.Rounded.ArrowForward) { vm.move(1) }
            if (!clip.isImage) actions += Action("Invertir", Icons.Rounded.FastRewind) { onClose(); vm.reverse() }
            if (!clip.isImage) actions += Action("Sacar audio", Icons.Rounded.GraphicEq) { onClose(); vm.extractAudio() }
        }
    }
    if (layer != null && vm.multi == null) {
        actions += Action(if (layer.hidden) "Mostrar" else "Ocultar",
            if (layer.hidden) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff, vm::toggleHidden)
        actions += Action("Copiar estilo", Icons.Rounded.Brush, vm::copyStyle)
    }
    if (vm.copiedStyle != null && (layer != null || vm.multi != null)) {
        actions += Action("Pegar estilo", Icons.Rounded.FormatPaint, vm::pasteStyle)
    }
    if (vm.multi != null) {
        actions += Action("Duplicar", Icons.Rounded.ContentCopy, vm::duplicate)
        actions += Action("Borrar", Icons.Rounded.Delete) { onClose(); vm.delete() }
    }
    Actions(actions)
}

@Composable
private fun NewSubtitles(vm: EditorViewModel, onClose: () -> Unit) {
    var lang by remember { mutableStateOf(Lang.ES) }
    var fromVideo by remember { mutableStateOf(true) }
    var writing by remember { mutableStateOf(false) }
    Chips(Lang.entries, lang, { it.label }) { lang = it }
    Chips(listOf(true, false), fromVideo, { if (it) "Voz de los videos" else "Voz de las pistas de audio" }) { fromVideo = it }
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Pill("Crear automáticos") { onClose(); vm.autoSubtitles(lang, fromVideo) }
        Spacer(Modifier.width(8.dp))
        TextButton(onClick = { writing = true }) { Text("Escribir yo") }
    }
    Text("La primera vez descarga el idioma (${lang.mb} MB). Después funciona sin internet.", fontSize = 11.sp, color = Muted)
    if (writing) TextDialog("Escribí lo que se dice", "", { writing = false }) {
        writing = false
        onClose()
        vm.manualSubtitles(it)
    }
}

@Composable
private fun SubtitleStyle(vm: EditorViewModel, l: Layer) {
    Cards(Template.entries, l.template, { it.label }, { Icons.Rounded.Subtitles }) { t ->
        vm.apply { it.copy(template = t) }
        vm.playLayer()
    }
    Label("Color del texto")
    Swatches(l.color) { c -> vm.apply { it.copy(color = c) } }
    Label("Color destacado")
    Swatches(l.highlight) { c -> vm.apply { it.copy(highlight = c) } }
    Label("Palabras por renglón")
    Chips((1..6).toList(), l.perLine, { "$it" }) { n -> vm.apply { it.copy(perLine = n) } }
    Label("Letra")
    Chips(Font.entries, l.font, { it.label }) { f -> vm.apply { it.copy(font = f) } }
}

/** Corregir palabras mal reconocidas. Tocar una la edita; vacía, se borra. */
@Composable
private fun WordEditor(vm: EditorViewModel, l: Layer) {
    var editing by remember { mutableStateOf<Int?>(null) }
    Label("Tocá una palabra para corregirla")
    l.words.withIndex().chunked(3).forEach { row ->
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
            row.forEach { (i, word) ->
                Text(word.text, fontSize = 13.sp, maxLines = 1,
                    modifier = Modifier.weight(1f).padding(end = 4.dp).clip(RoundedCornerShape(8.dp))
                        .background(Surface2).clickable { editing = i; vm.seek(l.startMs + word.startMs - l.trimMs) }
                        .padding(8.dp))
            }
            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
    val index = editing ?: return
    val word = l.words.getOrNull(index) ?: return
    var value by remember(index) { mutableStateOf(word.text) }
    AlertDialog(
        onDismissRequest = { editing = null },
        title = { Text("Palabra") },
        text = { OutlinedTextField(value, { value = it }, singleLine = true) },
        confirmButton = {
            TextButton(onClick = {
                val words = l.words.toMutableList()
                if (value.isBlank()) words.removeAt(index) else words[index] = word.copy(text = value.trim())
                vm.setWords(words)
                editing = null
            }) { Text("Guardar") }
        },
        dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancelar") } },
    )
}

@Composable
private fun AudioPanel(vm: EditorViewModel, picker: Pickers, onClose: () -> Unit) {
    var tab by remember { mutableStateOf("Música") }
    Chips(listOf("Música", "Sonidos", "Grabar"), tab, { it }) { tab = it }
    Spacer(Modifier.height(8.dp))
    when (tab) {
        "Sonidos" -> Sound.entries.forEach { s ->
            Item(s.label, "%.1f s".format(s.seconds), Icons.Rounded.GraphicEq) { onClose(); vm.addSound(s) }
        }
        "Grabar" -> Big("● Grabar voz en off", onClick = picker.record)
        else -> {
            Item("Música de tu celular", "Elegí un archivo de audio", Icons.Rounded.LibraryMusic) { onClose(); picker.music() }
            Item("Audio de un video", "Usa solo el sonido", Icons.Rounded.VideoFile) { onClose(); picker.videoAudio() }
        }
    }
}

/** Fondos generados: cada uno queda como una capa que se ajusta desde FX. */
@Composable
private fun BackdropPicker(vm: EditorViewModel, onClose: () -> Unit) {
    Label("Animados")
    Chips(FxType.entries.filter { it.backdrop }, null, { it.label }) { onClose(); vm.addBackdrop(listOf(it.new())) }
    Label("Combinaciones")
    Chips(BACKDROP_PRESETS, null, { it.first }) { preset ->
        onClose()
        // Cada efecto va en su capa, el primero queda abajo.
        preset.second.reversed().forEach { vm.addBackdrop(listOf(it)) }
    }
}

@Composable
private fun MediaPanel(vm: EditorViewModel, picker: Pickers, onClose: () -> Unit) {
    var tab by remember { mutableStateOf("Galería") }
    Chips(listOf("Galería", "Fondos", "Superponer"), tab, { it }) { tab = it }
    Spacer(Modifier.height(8.dp))
    when (tab) {
        "Fondos" -> {
        BackdropPicker(vm, onClose)
        Label("Lisos")
        Actions(listOf(
            "Negro" to (0xFF000000 to 0xFF000000), "Blanco" to (0xFFFFFFFF to 0xFFFFFFFF),
            "Violeta" to (0xFF4C1D95 to 0xFFD946EF), "Atardecer" to (0xFF35266E to 0xFFE08A52),
            "Océano" to (0xFF0F172A to 0xFF0E7490), "Croma" to (0xFF00B140 to 0xFF00B140),
        ).map { (name, c) ->
            Action(name, Icons.Rounded.Wallpaper) { onClose(); vm.addBackground(c.first.toInt(), c.second.toInt()) }
        })
        }
        "Superponer" -> {
            Big("Imagen sobre el video") { onClose(); picker.image() }
            Big("Video sobre el video", false) { onClose(); picker.overlayVideo() }
        }
        else -> Big("Abrir selector de fotos") { onClose(); picker.media() }
    }
}

@Composable
private fun EffectsPanel(vm: EditorViewModel) {
    var group by remember { mutableStateOf(VideoFx.SHAKE.group) }
    Chips(VideoFx.entries.map { it.group }.distinct(), group, { it }) { group = it }
    Spacer(Modifier.height(6.dp))
    Cards(VideoFx.entries.filter { it.group == group }, null, { it.label }, { Icons.Rounded.AutoFixHigh }) { vm.addFx(it) }
}

/** La de arriba de la lista es la que se ve por encima. */
@Composable
private fun LayersPanel(vm: EditorViewModel) {
    if (vm.project.layers.isEmpty()) {
        Text("Todavía no hay capas. Agregá texto, elementos, audio o efectos.", fontSize = 12.sp, color = Muted)
        return
    }
    vm.project.layers.asReversed().forEach { l ->
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(RoundedCornerShape(10.dp)).background(Surface2)
            .clickable { vm.select(l.id) }.padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(l.title(), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            IconButton({ vm.toggleHidden(l.id) }, Modifier.size(36.dp)) {
                Icon(if (l.hidden) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, "Ocultar o mostrar", Modifier.size(18.dp))
            }
            IconButton({ vm.toggleLock(l.id) }, Modifier.size(36.dp)) {
                Icon(if (l.locked) Icons.Rounded.Lock else Icons.Rounded.LockOpen, "Bloquear", Modifier.size(18.dp))
            }
            IconButton({ vm.moveOrder(l.id, 1) }, Modifier.size(36.dp)) { Icon(Icons.Rounded.KeyboardArrowUp, "Subir capa") }
            IconButton({ vm.moveOrder(l.id, -1) }, Modifier.size(36.dp)) { Icon(Icons.Rounded.KeyboardArrowDown, "Bajar capa") }
        }
    }
    TextButton(onClick = { vm.startMulti(); vm.selectAll() }) { Text("Agrupar varias") }
}

@Composable
private fun McpPanel(vm: EditorViewModel) {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    fun copy(value: String, notice: String) {
        clipboard.setText(androidx.compose.ui.text.AnnotatedString(value))
        vm.message = notice
    }
    val gallery = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) {
        vm.message = if (it.values.any { ok -> ok }) "La IA ya puede ver tu galería" else "Sin permiso, la IA no ve tu galería"
    }
    Big("Permitir que la IA vea mi galería", false) { gallery.launch(MEDIA_PERMISSIONS) }
    // Para que se vea la notificación del túnel; si no se concede, el túnel funciona igual.
    val notify = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { vm.setTunnel(true) }
    Text("Dejá que una IA con MCP edite tu proyecto.", fontSize = 12.sp, color = Muted)
    Label("Dirección para Claude")
    Chips(TunnelMode.entries, vm.tunnelMode, { it.label }) { vm.chooseTunnelMode(it) }
    if (vm.tunnelMode != TunnelMode.QUICK) {
        val ng = vm.tunnelMode == TunnelMode.NGROK
        Text(if (ng) "Creá una cuenta gratis en ngrok.com, copiá tu Authtoken y tu dominio fijo (Domains)."
        else "En Cloudflare Zero Trust creá un túnel con un dominio tuyo que apunte a http://localhost:8765 y copiá su token.",
            fontSize = 11.sp, color = Muted)
        androidx.compose.material3.OutlinedTextField(vm.tunnelKey, { vm.setTunnelAccount(it, vm.tunnelHost) },
            Modifier.fillMaxWidth().testTag("clave"), label = { Text(if (ng) "Authtoken" else "Token del túnel") }, singleLine = true,
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
        androidx.compose.material3.OutlinedTextField(vm.tunnelHost, { vm.setTunnelAccount(vm.tunnelKey, it) },
            Modifier.fillMaxWidth().testTag("dominio"), label = { Text(if (ng) "Dominio fijo" else "Dirección del túnel") }, singleLine = true)
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Conectar desde Claude (internet)", Modifier.weight(1f))
        Switch(vm.tunnelUrl != null, { on ->
            if (on && android.os.Build.VERSION.SDK_INT >= 33) notify.launch("android.permission.POST_NOTIFICATIONS")
            else vm.setTunnel(on)
        }, Modifier.testTag("tunel"))
    }
    val public = vm.tunnelUrl
    if (public != null) {
        if (public.isEmpty()) Text("Abriendo el túnel…", fontSize = 12.sp, color = Muted)
        else {
            Text(when (vm.tunnelReady) {
                true -> "Dirección lista para usar"
                false -> "La dirección todavía no existe en internet. Las rápidas de Cloudflare están fallando: probá \"Fija con ngrok\"."
                else -> "Comprobando la dirección, esperá antes de agregarla…"
            }, fontSize = 12.sp, color = if (vm.tunnelReady == true) Color(0xFF22C55E) else Color(0xFFFACC15))
            Big("Copiar enlace para Claude") { copy("$public/mcp/${vm.mcpToken}", "Enlace copiado") }
            Text("En Claude: Conectores → Agregar conector personalizado → pegá el enlace, sin inicio de sesión. " +
                (if (vm.tunnelMode == TunnelMode.QUICK) "Cambia cada vez que abrís el túnel. " else "Queda igual cada vez: se agrega una sola vez. ") +
                "No lo compartas: quien lo tenga puede editar tu proyecto.",
                fontSize = 11.sp, color = Muted)
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Servidor local", Modifier.weight(1f))
        Switch(vm.mcpOn, { vm.setMcp(it) }, Modifier.testTag("mcp"))
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Permitir desde otro equipo (Wi-Fi)", Modifier.weight(1f), fontSize = 13.sp)
        Switch(vm.mcpLan, { vm.setMcp(vm.mcpOn, it) })
    }
    if (vm.mcpLan) Text("Usalo solo en una red de confianza: la conexión no va cifrada.", fontSize = 11.sp, color = Muted)
    if (!vm.mcpOn) return
    val host = if (vm.mcpLan) localAddresses().firstOrNull() ?: "127.0.0.1" else "127.0.0.1"
    val url = "http://$host:8765/mcp"
    Label("Dirección local")
    Text(url, fontSize = 13.sp)
    Big("Copiar comando para Claude Code", false) {
        copy("claude mcp add --transport http droxm $url --header \"Authorization: Bearer ${vm.mcpToken}\"", "Comando copiado")
    }
    Big("Cambiar la clave", false) { vm.renewMcpToken() }
}

private fun Layer.title() = when (kind) {
    Kind.TEXT -> text
    Kind.FX -> "Efecto: ${videoFx.label}"
    Kind.AUDIO -> "Audio"
    Kind.SUBS -> "Subtítulos"
    Kind.IMAGE -> "Imagen"
    Kind.VIDEO -> "Video"
    Kind.PHONE -> "Celular"
    Kind.CAMERA -> "Cámara"
    Kind.BACKDROP -> "Fondo: ${effects.firstOrNull()?.type?.label ?: "vacío"}"
    Kind.GROUP -> "Grupo (${children.size})"
    Kind.PATH -> "Dibujo"
    else -> "Figura"
}

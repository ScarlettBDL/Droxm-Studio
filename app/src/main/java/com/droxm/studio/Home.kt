package com.droxm.studio

import android.graphics.BitmapFactory
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

fun spent(ms: Long): String {
    val min = ms / 60000
    return when {
        min < 1 -> "menos de 1 min"
        min < 60 -> "$min min"
        else -> "${min / 60} h ${min % 60} min"
    }
}

private fun ago(time: Long): String {
    val min = (System.currentTimeMillis() - time) / 60000
    return when {
        min < 1 -> "Recién"
        min < 60 -> "Hace $min min"
        min < 1440 -> "Hace ${min / 60} h"
        min < 2880 -> "Ayer"
        else -> "Hace ${min / 1440} días"
    }
}

@Composable
fun Home(vm: EditorViewModel) {
    var creating by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Entry?>(null) }
    var deleting by remember { mutableStateOf<Entry?>(null) }

    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
        Text("Droxm Studio", fontWeight = FontWeight.Bold, fontSize = 28.sp, modifier = Modifier.padding(top = 20.dp))
        Text(
            if (vm.projects.isEmpty()) "Tu primer video empieza acá"
            else "${vm.projects.size} ${if (vm.projects.size == 1) "proyecto" else "proyectos"} · ${spent(vm.projects.sumOf { it.info.workMs })} editando",
            color = Muted, fontSize = 13.sp,
        )
        Column(
            Modifier.fillMaxWidth().padding(vertical = 16.dp).clip(RoundedCornerShape(22.dp))
                .background(AccentBrush).clickable { creating = true }.padding(vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Rounded.AddCircle, null, Modifier.size(34.dp), tint = Color.White)
            Spacer(Modifier.height(6.dp))
            Text("Nuevo proyecto", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
            items(vm.projects, key = { it.info.id }) { entry ->
                Card(vm, entry, onRename = { renaming = entry }, onDelete = { deleting = entry })
            }
        }
    }

    if (creating) NewProject(vm) { creating = false }

    renaming?.let { e ->
        var name by remember(e) { mutableStateOf(e.info.name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Cambiar nombre") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = { vm.rename(e, name.trim()); renaming = null }) { Text("Guardar") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancelar") } },
        )
    }
    deleting?.let { e ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("¿Borrar \"${e.info.name}\"?") },
            text = { Text("Tus videos y fotos originales no se tocan.") },
            confirmButton = { TextButton(onClick = { vm.deleteProject(e); deleting = null }) { Text("Borrar") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun Card(vm: EditorViewModel, e: Entry, onRename: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val image = remember(e.info.id, e.info.modified) {
        BitmapFactory.decodeFile(vm.thumbFile(e.info.id).path)?.asImageBitmap()
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Surface1)
            .clickable { vm.open(e.info.id) }.padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(72.dp).clip(RoundedCornerShape(10.dp)).background(Surface2), Alignment.Center) {
            if (image != null) Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Icon(Icons.Rounded.Movie, null, tint = Muted)
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(e.info.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${e.project.ratio.label} · ${e.project.durationMs / 1000} s · ${spent(e.info.workMs)} editando",
                color = Muted, fontSize = 12.sp)
            Text(ago(e.info.modified), color = Muted, fontSize = 11.sp)
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Opciones") }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("Cambiar nombre") }, { menu = false; onRename() })
                DropdownMenuItem({ Text("Duplicar") }, { menu = false; vm.duplicateProject(e) })
                DropdownMenuItem({ Text("Borrar") }, { menu = false; onDelete() })
            }
        }
    }
}

@Composable
private fun NewProject(vm: EditorViewModel, onClose: () -> Unit) {
    var name by remember { mutableStateOf("Proyecto ${vm.projects.size + 1}") }
    var ratio by remember { mutableStateOf(Ratio.VERTICAL) }
    var hd by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Nuevo proyecto") },
        text = {
            Column {
                OutlinedTextField(name, { name = it }, label = { Text("Nombre") }, singleLine = true)
                Text("Formato", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 16.dp, bottom = 8.dp))
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.Bottom) {
                    Ratio.entries.forEach { r ->
                        val on = r == ratio
                        Column(Modifier.clip(RoundedCornerShape(8.dp)).clickable { ratio = r }.padding(6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            val side = 44.dp
                            val shape = RoundedCornerShape(4.dp)
                            Box(Modifier.size(
                                if (r.w >= r.h) side else side * r.w / r.h,
                                if (r.h >= r.w) side else side * r.h / r.w,
                            ).clip(shape).background(if (on) Accent else Surface2))
                            Text(r.label, fontSize = 12.sp, color = if (on) Color.White else Muted)
                        }
                    }
                }
                Text("Calidad al exportar", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp))
                Row {
                    FilterChip(!hd, { hd = false }, { Text("720p") }, Modifier.padding(end = 8.dp))
                    FilterChip(hd, { hd = true }, { Text("1080p") })
                }
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = { onClose(); vm.create(name.trim(), ratio, hd) }) { Text("Crear") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancelar") } },
    )
}

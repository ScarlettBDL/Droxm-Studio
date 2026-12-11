package com.droxm.studio

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

val Bg = Color(0xFF0D0D12)
val Surface1 = Color(0xFF17171F)
val Surface2 = Color(0xFF262631)
val Accent = Color(0xFF8B5CF6)
val Muted = Color(0xFF9494A6)

class MainActivity : ComponentActivity() {
    private val vm: EditorViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Accent, background = Bg, surface = Surface1, onPrimary = Color.White,
                surfaceContainerHigh = Surface1, secondaryContainer = Surface2)) {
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

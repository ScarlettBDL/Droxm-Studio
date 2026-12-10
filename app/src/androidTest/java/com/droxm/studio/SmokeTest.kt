package com.droxm.studio

import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class SmokeTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test
    fun arrastre() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "foto.png")
        file.outputStream().use {
            Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        val clip = Clip(1, Uri.fromFile(file).toString(), true, 600000, 0, 8000, 64, 64)
        File(context.filesDir, "project.json").writeText(Project(listOf(clip)).toJson())
        ActivityScenario.launch(MainActivity::class.java).use {
            val play = rule.onNodeWithContentDescription("Reproducir").fetchSemanticsNode().boundsInRoot
            val density = context.resources.displayMetrics.density
            fun time() = rule.onNodeWithText("/ 00:08.0", substring = true).fetchSemanticsNode()
                .config.toString()
            for ((name, y) in listOf("clip" to 40f, "vacio" to 130f)) {
                val at = play.bottom + y * density
                Log.i("DIAG", "$name antes ${time()}")
                rule.onRoot().performTouchInput {
                    swipe(Offset(width * 0.85f, at), Offset(width * 0.15f, at), 600)
                }
                rule.waitForIdle()
                Log.i("DIAG", "$name despues ${time()}")
            }
        }
    }
}

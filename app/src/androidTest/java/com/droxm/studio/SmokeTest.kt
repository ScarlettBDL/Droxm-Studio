package com.droxm.studio

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class SmokeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun image(): String {
        val file = File(context.cacheDir, "foto.png")
        val bitmap = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.CYAN) }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return Uri.fromFile(file).toString()
    }

    private fun export(project: Project) {
        val done = CountDownLatch(1)
        var error: String? = null
        instrumentation.runOnMainSync {
            Exporter(context, Renderer(context)).start(project, false) { error = it; done.countDown() }
        }
        assertTrue("La exportación no terminó", done.await(240, TimeUnit.SECONDS))
        assertNull(error)
    }

    private fun layers(uri: String): List<Layer> {
        val moving = Prop(0.2f).addKey(0, 0.2f).addKey(900, 0.8f).ease(0, Ease.BOUNCE)
        return listOf(
            Layer(1, Kind.TEXT, 0, 1500, text = "Hola\nDroxm", x = moving, fx = Fx.OUTLINE, animIn = Anim.TYPE),
            Layer(2, Kind.STAR, 0, 1500, color = Color.MAGENTA, fx = Fx.GLOW, animIn = Anim.SPIN, animOut = Anim.ZOOM),
            Layer(3, Kind.IMAGE, 0, 1500, uri = uri, mask = Mask.CIRCLE, fx = Fx.SHADOW),
        )
    }

    @Test
    fun abreLaApp() {
        ActivityScenario.launch(MainActivity::class.java).use { Thread.sleep(2000) }
    }

    @Test
    fun guardaYCargaElProyecto() {
        val clip = Clip(9, "content://x", false, 5000, 100, 2000, 640, 480, speed = 2f,
            filter = Filter.SEPIA, transition = Transition.FLASH)
        val project = Project(listOf(clip), layers("content://y"), Ratio.SQUARE)
        assertEquals(project, Project.fromJson(project.toJson()))
    }

    @Test
    fun exportaFotosCapasYVideoConEfectos() {
        val uri = image()
        val photo = Clip(10, uri, true, 600_000, 0, 1500, 640, 480, filter = Filter.BW)
        export(Project(listOf(photo, photo.copy(id = 11, transition = Transition.FADE)), layers(uri)))

        // El resultado vuelve a entrar como video, con velocidad, filtro y audio extraído.
        val first = File(context.cacheDir, "video.mp4")
        val resolver = context.contentResolver
        val collection = android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        resolver.query(collection, arrayOf("_id"), null, null, "_id DESC")!!.use { cursor ->
            assertTrue(cursor.moveToFirst())
            val saved = android.content.ContentUris.withAppendedId(collection, cursor.getLong(0))
            resolver.openInputStream(saved)!!.use { input -> first.outputStream().use { input.copyTo(it) } }
        }
        val retriever = MediaMetadataRetriever()
        retriever.setDataSource(first.absolutePath)
        val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
        retriever.release()
        assertTrue("Duración inesperada: $duration", duration in 2500..3600)

        val video = Uri.fromFile(first).toString()
        val clip = Clip(12, video, false, duration, 200, 1000, 720, 1280, speed = 2f, volume = 0.5f,
            filter = Filter.WARM, bright = 0.2f)
        val audio = Layer(4, Kind.AUDIO, 300, 600, uri = video, srcMs = duration, volume = 0.7f)
        export(Project(listOf(clip, photo.copy(id = 13)), layers(uri) + audio))
    }
}

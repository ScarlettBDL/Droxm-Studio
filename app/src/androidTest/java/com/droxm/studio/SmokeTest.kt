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

    @Test
    fun exportaMovimientoGiroYMuchosClips() {
        val uri = image()
        val motions = Motion.entries
        val clips = (0 until 12).map { i ->
            Clip(i + 1L, uri, true, 600_000, 0, 700, 640, 480,
                motion = motions[i % motions.size], turn = i % 4, mirror = i % 2 == 1)
        }
        export(Project(clips = clips, layers = layers(uri)))
    }

    @Test
    fun exportaFormasAnimacionesFiltrosYBarrido() {
        val uri = image()
        val clips = Filter.entries.mapIndexed { i, f ->
            Clip(i + 1L, uri, true, 600_000, 0, 600, 640, 480, filter = f,
                transition = if (i % 2 == 1) Transition.WIPE else Transition.FADE)
        }
        val anims = Anim.entries.filter { it != Anim.TYPE }
        val shapes = listOf(Kind.HEART, Kind.ARROW, Kind.STAR, Kind.RECT)
        val extra = anims.mapIndexed { i, a ->
            Layer(100L + i, shapes[i % shapes.size], 0, 1500, animIn = a, animOut = a, hidden = i == 0)
        }
        // Un corazón rosa tiene que verse en el cuadro: con el barrido en 0 el primer clip está limpio.
        export(Project(clips = clips, layers = layers(uri) + extra))
        val back = Project.fromJson(Project(clips = clips, layers = extra).toJson())
        assertTrue(back.layers.first().hidden)
        assertEquals(Kind.HEART, back.layers.first().kind)
    }

    @Test
    fun dibujaYExportaPlantillasGruposYTrazos() {
        val uri = image()
        val words = listOf("una", "dos", "tres", "cuatro").mapIndexed { i, w -> Word(w, i * 300L, i * 300L + 250) }
        val path = Layer(20, Kind.PATH, 0, 1500, points = listOf(Pt(-0.2f, 0f), Pt(0f, 0.2f), Pt(0.2f, 0f)), filled = true, closed = true)
        val group = Layer(21, Kind.GROUP, 0, 1500, children = layers(uri), scale = Prop(0.8f))
        val renderer = Renderer(context)
        for (template in Template.entries) {
            val subs = Layer(22, Kind.SUBS, 0, 1500, words = words, template = template)
            val frame = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888)
            renderer.draw(android.graphics.Canvas(frame), 360f, 640f, 700, Project(layers = listOf(subs)))
            var painted = 0
            for (x in 0 until 360 step 2) for (y in 280 until 360 step 2) if (Color.alpha(frame.getPixel(x, y)) > 0) painted++
            assertTrue("La plantilla $template no dibuja nada", painted > 20)
        }
        val subs = Layer(22, Kind.SUBS, 0, 1500, words = words, template = Template.NEON)
        export(Project(listOf(Clip(10, uri, true, 600_000, 0, 1500, 640, 480)), listOf(path, group, subs)))
        val project = Project(layers = listOf(path, group, subs))
        assertEquals(project, Project.fromJson(project.toJson()))
    }

    /** Baja el idioma de verdad y reconoce una voz sintética metida en un video AAC. */
    @Test
    fun subtitulosAutomaticos() {
        val wav = File(context.cacheDir, "voz.wav")
        android.os.ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/voz.wav")
        ).use { input -> wav.outputStream().use { input.copyTo(it) } }
        assertTrue("Falta la voz de prueba", wav.length() > 10_000)

        val photo = image()
        val voice = Layer(30, Kind.AUDIO, 0, 7000, uri = Uri.fromFile(wav).toString(), srcMs = 7000)
        export(Project(listOf(Clip(10, photo, true, 600_000, 0, 7000, 640, 480)), listOf(voice)))
        val movie = File(context.cacheDir, "hablado.mp4")
        val resolver = context.contentResolver
        val collection = android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        resolver.query(collection, arrayOf("_id"), null, null, "_id DESC")!!.use { cursor ->
            assertTrue(cursor.moveToFirst())
            val saved = android.content.ContentUris.withAppendedId(collection, cursor.getLong(0))
            resolver.openInputStream(saved)!!.use { input -> movie.outputStream().use { input.copyTo(it) } }
        }
        val words = Transcriber.run(context, Lang.ES, listOf(Source(Uri.fromFile(movie).toString(), 0, 7000, 1000, 1f))) {}
        android.util.Log.i("VOZ", words.joinToString(" ") { "${it.text}@${it.startMs}" })
        val heard = words.map { it.text }
        assertTrue("No reconoció la voz: $heard",
            heard.count { it in setOf("hola", "mundo", "esta", "es", "una", "prueba", "video", "uno", "dos", "tres", "cuatro", "cinco") } >= 4)
        assertTrue(words.first().startMs >= 1000)
    }
}

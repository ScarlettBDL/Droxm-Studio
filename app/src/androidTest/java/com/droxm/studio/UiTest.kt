package com.droxm.studio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class UiTest {
    @get:Rule val rule = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun shell(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .use { it.readBytes() }
    }

    private fun shot(name: String) {
        // Sin esto la captura puede salir antes de que se dibuje lo último.
        if (rule.mainClock.autoAdvance) rule.waitForIdle()
        Thread.sleep(700)
        shell("mkdir -p /data/local/tmp/shots")
        shell("screencap -p /data/local/tmp/shots/$name.png")
    }

    @Before
    fun clean() {
        File(context.filesDir, "projects").deleteRecursively()
        File(context.filesDir, "project.json").delete()
    }

    /** Milisegundos que muestra el contador "mm:ss.d / mm:ss.d". */
    private fun time(): Long {
        val text = rule.onNodeWithTag("tiempo").fetchSemanticsNode().config[SemanticsProperties.Text].first().text
        val (m, s, d) = Regex("""(\d+):(\d+)\.(\d)""").find(text)!!.destructured
        return m.toLong() * 60000 + s.toLong() * 1000 + d.toLong() * 100
    }

    /** Mira en la pantalla real un cuadrado de la vista previa. */
    private fun previewHas(x: Float, y: Float, match: (Int, Int, Int) -> Boolean): Boolean {
        val box = rule.onNodeWithTag("preview").fetchSemanticsNode().boundsInWindow
        val screen = instrumentation.uiAutomation.takeScreenshot()
        val cx = (box.left + box.width * x).toInt()
        val cy = (box.top + box.height * y).toInt()
        val r = (box.width * 0.12f).toInt()
        for (px in cx - r..cx + r step 2) for (py in cy - r / 2..cy + r / 2 step 2) {
            val c = screen.getPixel(px.coerceIn(0, screen.width - 1), py.coerceIn(0, screen.height - 1))
            if (match(Color.red(c), Color.green(c), Color.blue(c))) return true
        }
        return false
    }

    private fun image(): String {
        val file = File(context.cacheDir, "foto.png")
        val bitmap = Bitmap.createBitmap(720, 1280, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(20, 90, 140))
        canvas.drawCircle(360f, 300f, 200f, Paint().apply { color = Color.YELLOW })
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return Uri.fromFile(file).toString()
    }

    /** Un video real de 3 segundos, hecho con el propio exportador. */
    private fun video(image: String): String {
        val done = CountDownLatch(1)
        var error: String? = null
        val project = Project(listOf(Clip(1, image, true, 600_000, 0, 3000, 720, 1280)))
        instrumentation.runOnMainSync {
            Exporter(context, Renderer(context)).start(project, false) { error = it; done.countDown() }
        }
        assertTrue(done.await(240, TimeUnit.SECONDS))
        assertNull(error)
        val out = File(context.cacheDir, "base.mp4")
        val collection = android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        context.contentResolver.query(collection, arrayOf("_id"), null, null, "_id DESC")!!.use { c ->
            assertTrue(c.moveToFirst())
            context.contentResolver.openInputStream(android.content.ContentUris.withAppendedId(collection, c.getLong(0)))!!
                .use { input -> out.outputStream().use { input.copyTo(it) } }
        }
        return Uri.fromFile(out).toString()
    }

    /** Avanza la app mientras reproduce (con el reloj automático nunca quedaría quieta). */
    private fun run(ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            rule.mainClock.advanceTimeBy(32)
            Thread.sleep(32)
        }
    }

    @Test
    fun inicioYProyectoNuevo() {
        ActivityScenario.launch(MainActivity::class.java).use {
            shot("1-inicio-vacio")
            rule.onNodeWithText("Nuevo proyecto").performClick()
            shot("2-crear")
            rule.onNodeWithText("Crear").performClick()
            rule.onNodeWithText("Medios").assertIsDisplayed()
            shot("3-editor-vacio")
            rule.onNodeWithText("Medios").performClick()
            shot("3b-panel-medios")
            rule.onNodeWithText("Abrir selector de fotos").performClick()
            shot("4-selector")
            shell("input keyevent KEYCODE_BACK")
            Thread.sleep(1500)
            rule.onNodeWithContentDescription("Volver al inicio").performClick()
            rule.onNodeWithText("Proyecto 1").assertIsDisplayed()
            shot("5-inicio-con-proyecto")
        }
    }

    @Test
    fun edicion() {
        val photo = image()
        val movie = video(photo)
        val store = Store(context)
        val clips = listOf(
            Clip(10, photo, true, 600_000, 0, 3000, 720, 1280),
            Clip(11, movie, false, 3000, 0, 3000, 720, 1280),
        )
        val text = Layer(12, Kind.TEXT, 0, 5000, text = "Hola", scale = Prop(2f), fx = Fx.OUTLINE)
        store.save(Entry(Info(5, "Demo"), Project(clips, listOf(text))))

        ActivityScenario.launch(MainActivity::class.java).use {
            rule.onNodeWithText("Demo").performClick()
            shot("6-editor")

            rule.onNodeWithTag("timeline").performTouchInput { swipeLeft(width * 0.8f, width * 0.5f, 600) }
            rule.waitForIdle()
            assertTrue("La línea de tiempo no se movió", time() > 200)

            rule.onNodeWithTag("progreso").performTouchInput { swipeRight(left + 20, right * 0.75f, 600) }
            rule.waitForIdle()
            assertTrue("La barra de progreso no se movió: ${time()}", time() > 3000)
            Thread.sleep(1500)
            shot("7-sobre-el-video")
            // El video se ve (círculo amarillo) y la capa de texto queda dibujada encima (blanco).
            assertTrue("No se ve el video", previewHas(0.5f, 300f / 1280) { r, g, b -> r > 180 && g > 180 && b < 110 })
            assertTrue("No se ve el texto", previewHas(0.5f, 0.5f) { r, g, b -> r > 225 && g > 225 && b > 225 })

            // Reproducir dentro del video tiene que avanzar.
            val before = time()
            rule.mainClock.autoAdvance = false
            rule.onNodeWithContentDescription("Reproducir").performClick()
            run(2000)
            rule.onNodeWithContentDescription("Reproducir").performClick()
            run(300)
            rule.mainClock.autoAdvance = true
            assertTrue("No reprodujo: $before -> ${time()}", time() > before + 500)

            // Elegir la capa y ajustarla: los deslizadores tienen que responder al arrastre.
            rule.onNodeWithText("Hola").performClick()
            rule.onNodeWithText("Transformar").performScrollTo().performClick()
            rule.onNodeWithTag("Tamaño").performTouchInput { swipeRight(centerX, right * 0.9f, 500) }
            rule.waitForIdle()
            rule.onNodeWithContentDescription("Listo").performClick()

            // Ponerle una animación la tiene que mostrar.
            rule.onNodeWithText("Animación").performScrollTo().performClick()
            rule.waitForIdle()
            shot("8-animaciones")
            rule.mainClock.autoAdvance = false
            rule.onAllNodesWithText("Zoom").onFirst().performClick()
            run(2000)
            rule.mainClock.autoAdvance = true
            assertTrue("La vista de la animación no corrió: ${time()}", time() in 700..1100)
            rule.onNodeWithContentDescription("Listo").performClick()

            // Keyframes: uno al inicio, otro más adelante con otro tamaño.
            rule.onNodeWithText("Curvas").performScrollTo().performClick()
            for (x in listOf(0.01f, 0.2f, 0.4f)) {
                rule.onNodeWithTag("progreso").performTouchInput { click(percentOffset(x, 0.5f)) }
                rule.onNodeWithText("◆ Agregar").performClick()
            }
            // Se pueden quitar, y la curva se puede dibujar a mano.
            rule.onNodeWithText("◆ Quitar este").performClick()
            rule.onNodeWithText("Propia").performScrollTo().performClick()
            rule.onNodeWithTag("curva").performScrollTo()
            rule.onNodeWithTag("curva").performTouchInput { swipe(percentOffset(0.4f, 0.8f), percentOffset(0.8f, 0.8f), 400) }
            shot("9-keyframes")
            rule.onNodeWithContentDescription("Listo").performClick()

            // Acortar la capa arrastrando su borde.
            rule.onNodeWithTag("fin", useUnmergedTree = true).performTouchInput { swipeLeft(centerX, centerX - 120, 500) }
            rule.waitForIdle()
            shot("10-recorte")
            rule.onNodeWithContentDescription("Volver al inicio").performClick()
        }

        val saved = Store(context).list().first()
        val layer = saved.project.layers.single()
        assertTrue("El deslizador no cambió el tamaño: ${layer.scale}", layer.scale.at(0) > 2.2f)
        assertEquals(Anim.ZOOM, layer.animIn)
        assertEquals(2, layer.keyTimes.size)
        assertEquals(Ease.CUSTOM, layer.x.keys.first().ease)
        assertTrue("La curva no cambió: ${layer.x.keys.first().bezier}", layer.x.keys.first().bezier != Bezier())
        assertTrue("El borde no acortó la capa: ${layer.durMs}", layer.durMs < 5000)
    }

    @Test
    fun dibujoVariasYSubtitulos() {
        val photo = image()
        val store = Store(context)
        store.save(Entry(Info(6, "Capas"), Project(
            listOf(Clip(1, photo, true, 600_000, 0, 5000, 720, 1280)),
            listOf(Layer(2, Kind.TEXT, 0, 3000, text = "Uno", y = Prop(0.3f)),
                Layer(3, Kind.TEXT, 0, 3000, text = "Dos", y = Prop(0.5f))),
        )))
        ActivityScenario.launch(MainActivity::class.java).use {
            rule.onNodeWithText("Capas").performClick()

            // Misma animación a dos textos a la vez.
            rule.onNodeWithContentDescription("Seleccionar varias").performClick()
            rule.onNodeWithText("Uno").performClick()
            rule.onNodeWithText("Dos").performClick()
            rule.onNodeWithText("Animación").performScrollTo().performClick()
            rule.waitForIdle()
            rule.mainClock.autoAdvance = false
            rule.onAllNodesWithText("Fundido").onFirst().performClick()
            run(1500)
            rule.mainClock.autoAdvance = true
            rule.onNodeWithContentDescription("Listo").performClick()
            shot("11-varias")
            rule.onNodeWithText("Agrupar").performScrollTo().performClick()
            rule.onNodeWithText("Unir 2 capas").performClick()
            rule.onNodeWithText("Grupo (2)").assertExists()
            shot("12-grupo")

            // Dibujar con el lápiz.
            rule.onNodeWithContentDescription("Seleccionar varias").performClick()
            rule.onNodeWithContentDescription("Seleccionar varias").performClick()
            rule.onNodeWithText("Grupo (2)").performClick()
            rule.onNodeWithContentDescription("Volver al inicio").assertExists()
        }
        var saved = Store(context).list().first().project
        val group = saved.layers.single()
        assertEquals(Kind.GROUP, group.kind)
        assertTrue(group.children.all { it.animIn == Anim.FADE })

        ActivityScenario.launch(MainActivity::class.java).use {
            rule.onNodeWithText("Capas").performClick()
            rule.onNodeWithText("Vectores").performScrollTo().performClick()
            rule.onNodeWithText("Lápiz").performClick()
            rule.onNodeWithTag("preview").performTouchInput { swipe(percentOffset(0.2f, 0.7f), percentOffset(0.8f, 0.8f), 500) }
            rule.waitForIdle()
            shot("13-dibujo")
            rule.onNodeWithText("Listo").performClick()
            rule.onNodeWithText("Dibujo").assertExists()
            rule.onNodeWithContentDescription("Listo").assertDoesNotExist()

            // Subtítulos escritos a mano, con cambio de plantilla.
            rule.onNodeWithText("Dibujo").performClick()
            rule.onNodeWithText("Dibujo").assertExists()
            rule.onNodeWithTag("timeline").performTouchInput { click(percentOffset(0.05f, 0.98f)) }
            rule.onNodeWithText("Subtítulos").performScrollTo().performClick()
            rule.onNodeWithText("Escribir yo").performClick()
            rule.onNode(hasSetTextAction()).performTextInput("hola esto es una prueba")
            rule.onNodeWithText("Aceptar").performClick()
            rule.onNodeWithText("Plantilla").performClick()
            rule.waitForIdle()
            rule.mainClock.autoAdvance = false
            rule.onNodeWithText("Sube y cae").performClick()
            run(1200)
            rule.mainClock.autoAdvance = true
            shot("14-subtitulos")
        }
        saved = Store(context).list().first().project
        val drawn = saved.layers.single { it.kind == Kind.PATH }.points
        // El trazo tiene que llegar hasta donde llegó el dedo.
        assertTrue("Trazo cortado: $drawn", drawn.size > 8 && drawn.maxOf { it.x } - drawn.minOf { it.x } > 0.5f)
        val subs = saved.layers.single { it.kind == Kind.SUBS }
        assertEquals(5, subs.words.size)
        assertEquals(Template.JUMP, subs.template)
    }

    @Test
    fun efectosSonidosYCapas() {
        val photo = image()
        val store = Store(context)
        store.save(Entry(Info(7, "Prueba FX"), Project(listOf(Clip(1, photo, true, 600_000, 0, 4000, 720, 1280)))))
        ActivityScenario.launch(MainActivity::class.java).use {
            rule.onNodeWithText("Prueba FX").performClick()
            shot("15-editor-nuevo")
            rule.onNodeWithText("Efectos").performScrollTo().performClick()
            shot("16-panel-efectos")
            rule.mainClock.autoAdvance = false
            rule.onNodeWithText("Shake").performClick()
            run(2500)
            rule.mainClock.autoAdvance = true
            shot("17-con-efecto")
            rule.onNodeWithContentDescription("Deseleccionar").performClick()
            rule.onNodeWithText("Audio").performScrollTo().performClick()
            rule.onNodeWithText("Sonidos").performClick()
            rule.onNodeWithText("Ding").performClick()
            rule.onNodeWithContentDescription("Ver capas").performClick()
            shot("18-capas")
            rule.onNodeWithContentDescription("Volver al inicio").performClick()
        }
        val saved = Store(context).list().first().project
        assertEquals(VideoFx.SHAKE, saved.layers.single { it.kind == Kind.FX }.videoFx)
        assertEquals(1, saved.layers.count { it.kind == Kind.AUDIO })

        // Todos los efectos y transiciones tienen que poder exportarse.
        val fx = VideoFx.entries.mapIndexed { i, f -> Layer(100L + i, Kind.FX, i * 200L, 400, videoFx = f) }
        val clips = Transition.entries.mapIndexed { i, t -> Clip(200L + i, photo, true, 600_000, 0, 800, 720, 1280, transition = t) }
        val done = CountDownLatch(1)
        var error: String? = null
        instrumentation.runOnMainSync {
            Exporter(context, Renderer(context)).start(Project(clips, saved.layers + fx), false) { error = it; done.countDown() }
        }
        assertTrue(done.await(240, TimeUnit.SECONDS))
        assertNull(error)
    }

    /** Croma, video sobre video, invertir, ruido, ritmo, GIF y 4K. */
    @Test
    fun procesos() {
        val photo = image()
        val movie = video(photo)

        // El croma vuelve transparente el verde y deja lo demás.
        val green = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        green.eraseColor(Color.rgb(0, 177, 64))
        green.setPixel(0, 0, Color.RED)
        val keyed = chromaKey(green, 0xFF00B140.toInt())
        assertEquals(0, Color.alpha(keyed.getPixel(4, 4)))
        assertEquals(255, Color.alpha(keyed.getPixel(0, 0)))

        val frames = File(context.cacheDir, "pip").apply { deleteRecursively() }
        extractFrames(context, movie, frames, 1000)
        assertEquals(PIP_FPS, frames.listFiles()!!.size)

        val reversed = File(context.cacheDir, "alreves.mp4")
        reverseVideo(context, movie, 0, 1000, reversed)
        val r = android.media.MediaMetadataRetriever()
        r.setDataSource(reversed.absolutePath)
        val length = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
        // El círculo amarillo de arriba tiene que seguir en su lugar y con su color.
        val first = r.getFrameAtTime(0)!!
        val dot = first.getPixel(first.width / 2, first.height * 300 / 1280)
        r.release()
        assertTrue("Largo: $length", length in 800..1200)
        assertTrue("Color: ${Integer.toHexString(dot)}", Color.red(dot) > 170 && Color.green(dot) > 170 && Color.blue(dot) < 120)

        // Un golpe cada medio segundo sobre un zumbido bajo.
        val rate = 8000
        val random = java.util.Random(1)
        val samples = ShortArray(rate * 4) { i ->
            val hit = i % (rate / 2) < rate / 20 && i >= rate / 2
            (if (hit) (12000 * kotlin.math.sin(i * 0.9)).toInt() else random.nextInt(200) - 100).toShort()
        }
        val wav = File(context.cacheDir, "golpes.wav")
        writeWav(Pcm(samples, rate), wav)
        val pcm = decodeAudio(context, Uri.fromFile(wav).toString())
        assertEquals(rate, pcm.rate)
        assertEquals(samples.size, pcm.samples.size)
        val beats = findBeats(pcm)
        assertEquals("Golpes: $beats", 7, beats.size)
        val clean = denoise(pcm).samples
        fun loud(s: ShortArray, from: Int, to: Int) = (from until to).sumOf { kotlin.math.abs(s[it].toInt()) } / (to - from)
        assertTrue("No bajó el ruido", loud(clean, 2000, 3500) < loud(samples, 2000, 3500) / 3)
        assertTrue("Se comió el golpe", loud(clean, rate / 2 + 100, rate / 2 + 350) > 4000)

        fun export(project: Project, uhd: Boolean, gif: Boolean): String? {
            val done = CountDownLatch(1)
            var error: String? = null
            instrumentation.runOnMainSync {
                Exporter(context, Renderer(context)).start(project, false, uhd, gif) { error = it; done.countDown() }
            }
            assertTrue(done.await(240, TimeUnit.SECONDS))
            return error
        }
        val pip = Layer(2, Kind.VIDEO, 0, 1000, uri = frames.absolutePath, srcMs = 1000, chroma = 0xFF00B140.toInt())
        val project = Project(listOf(Clip(1, photo, true, 600_000, 0, 1000, 720, 1280)), listOf(pip))
        assertNull(export(project, false, true))
        context.contentResolver.query(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf("_id"),
            "mime_type='image/gif'", null, "_id DESC")!!.use { c ->
            assertTrue("No se guardó el GIF", c.moveToFirst())
            val uri = android.content.ContentUris.withAppendedId(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0))
            val gif = android.graphics.ImageDecoder.decodeBitmap(
                android.graphics.ImageDecoder.createSource(context.contentResolver, uri)) { d, _, _ ->
                d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            }
            assertEquals(360, gif.width)
            val bg = gif.getPixel(20, gif.height - 20)
            assertTrue("Color del GIF: ${Integer.toHexString(bg)}", Color.blue(bg) > 90 && Color.red(bg) < 80)
        }
        // El 4K depende del codificador de cada equipo: si no puede, tiene que avisar y no colgarse.
        export(project, true, false)
    }

    /** Una IA conectada por MCP puede armar un video, y sin la clave no entra nadie. */
    @Test
    fun mcp() {
        lateinit var vm: EditorViewModel
        instrumentation.runOnMainSync { vm = EditorViewModel(context.applicationContext as android.app.Application) }
        val server = McpServer("clave", McpTools(vm, File(context.filesDir, "frames")), port = 0)

        fun post(body: String, token: String = "clave", extra: String = ""): Pair<Int, String> =
            java.net.Socket("127.0.0.1", server.port).use { s ->
                s.soTimeout = 60_000
                val data = body.toByteArray()
                s.getOutputStream().write(("POST /mcp HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer $token\r\n$extra" +
                    "Content-Length: ${data.size}\r\n\r\n").toByteArray() + data)
                val reply = String(s.getInputStream().readBytes())
                reply.split(' ')[1].toInt() to reply.substringAfter("\r\n\r\n")
            }

        fun tool(name: String, args: String = "{}"): org.json.JSONObject {
            val (status, body) = post("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"$name","arguments":$args}}""")
            assertEquals(200, status)
            return org.json.JSONObject(body).getJSONObject("result")
        }

        fun ok(name: String, args: String = "{}") = tool(name, args).also { assertFalse("$name: $it", it.optBoolean("isError")) }
            .getJSONArray("content").getJSONObject(0)

        try {
            assertEquals(401, post("{}", token = "otra").first)
            assertEquals(403, post("{}", extra = "Origin: https://ejemplo.com\r\n").first)
            val hello = post("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18"}}""")
            assertTrue(hello.second, hello.second.contains("droxm-studio"))
            assertEquals(202, post("""{"jsonrpc":"2.0","method":"notifications/initialized"}""").first)
            assertTrue(post("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""").second.contains("add_text"))

            assertTrue(tool("get_project").getBoolean("isError"))
            ok("create_project", """{"name":"Hecho por IA","ratio":"SQUARE"}""")
            ok("add_background", """{"color":"#0000FF"}""")
            ok("add_text", """{"text":"Hola","start":0,"duration":2,"scale":2,"color":"#FFFF00"}""")
            ok("add_effect", """{"effect":"VIGNETTE"}""")
            val project = org.json.JSONObject(ok("get_project").getString("text"))
            assertEquals("SQUARE", project.getString("ratio"))
            assertEquals(2, project.getJSONArray("layers").length())
            val id = project.getJSONArray("layers").getJSONObject(0).getLong("id")
            ok("edit_layer", """{"id":$id,"text":"Chau"}""")
            assertTrue(tool("edit_layer", """{"id":$id,"anim_in":"NADA_DE_ESO"}""").getBoolean("isError"))
            assertEquals("image", ok("see_frame", """{"time":1}""").getString("type"))
            ok("undo")
            assertTrue(ok("get_project").getString("text").contains("Hola"))
        } finally {
            server.stop()
        }
    }

    /** El túnel de verdad: de internet al servidor de la app y de vuelta. */
    @Test
    fun tunel() {
        lateinit var vm: EditorViewModel
        instrumentation.runOnMainSync { vm = EditorViewModel(context.applicationContext as android.app.Application) }
        val server = McpServer("clavelarga", McpTools(vm, File(context.filesDir, "frames")), port = 0)
        val tunnel = Tunnel(context)
        try {
            assertTrue("Falta el programa del túnel", tunnel.binary.exists())
            val ready = CountDownLatch(1)
            var public = ""
            var end = ""
            ActivityScenario.launch(MainActivity::class.java).use {
                tunnel.start(server.port, { public = it; ready.countDown() }, { end = it; ready.countDown() })
                assertTrue("El túnel no abrió", ready.await(90, TimeUnit.SECONDS))
                assertTrue("El túnel se cortó: $end", public.startsWith("https://"))

                fun post(path: String): Pair<Int, String> {
                    val c = java.net.URL(public + path).openConnection() as java.net.HttpURLConnection
                    c.connectTimeout = 10_000
                    c.readTimeout = 20_000
                    c.requestMethod = "POST"
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json")
                    c.setRequestProperty("Accept", "application/json, text/event-stream")
                    c.outputStream.use { it.write("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}""".toByteArray()) }
                    val code = c.responseCode
                    return code to if (code == 200) c.inputStream.use { String(it.readBytes()) } else ""
                }
                // El nombre nuevo tarda un poco en existir en internet. Si se pregunta antes, el "no existe"
                // queda guardado en el DNS y ya no se resuelve.
                Thread.sleep(30_000)
                var answer = 0 to ""
                var error = ""
                val limit = System.currentTimeMillis() + 120_000
                while (answer.first != 200 && System.currentTimeMillis() < limit) {
                    Thread.sleep(5_000)
                    runCatching { answer = post("/mcp/clavelarga") }.onFailure { error = it.toString() }
                }
                // Si la dirección nueva nunca llegó a existir, el problema es del servicio de Cloudflare y no de la app.
                org.junit.Assume.assumeFalse("Cloudflare no publicó la dirección: $error", "UnknownHostException" in error && answer.first == 0)
                assertEquals("Sin respuesta por el túnel: $error", 200, answer.first)
                assertTrue(answer.second.contains("add_text"))
                assertEquals(404, post("/mcp/otra").first)
            }
        } finally {
            tunnel.stop()
            server.stop()
        }
    }

    /** Las herramientas de la IA sobre galería, animación, audio, lotes y exportación. */
    @Test
    fun mcpCompleto() {
        MEDIA_PERMISSIONS.forEach {
            instrumentation.uiAutomation.executeShellCommand("pm grant ${context.packageName} $it").close()
        }
        val photo = image()
        val movie = video(photo)
        // El video de prueba se publica en la galería para que la IA lo encuentre.
        val values = android.content.ContentValues().apply {
            put("_display_name", "ia_prueba_${System.currentTimeMillis()}.mp4")
            put("mime_type", "video/mp4")
            put("relative_path", "Movies/DroxmStudio")
        }
        val published = context.contentResolver.insert(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)!!
        context.contentResolver.openOutputStream(published)!!.use { out ->
            context.contentResolver.openInputStream(Uri.parse(movie))!!.use { it.copyTo(out) }
        }

        lateinit var vm: EditorViewModel
        instrumentation.runOnMainSync { vm = EditorViewModel(context.applicationContext as android.app.Application) }
        val tools = McpTools(vm, File(context.filesDir, "frames"))
        fun call(name: String, args: String = "{}") = tools.call(name, org.json.JSONObject(args)).getJSONObject(0)
        fun say(name: String, args: String = "{}") = call(name, args).getString("text")
        fun project() = org.json.JSONObject(say("get_project"))
        fun layers() = project().getJSONArray("layers")
        fun clips() = project().getJSONArray("clips")
        fun lastLayer() = layers().getJSONObject(layers().length() - 1).getLong("id")

        say("create_project", """{"name":"IA completa"}""")
        val found = org.json.JSONArray(say("list_media", """{"type":"video","search":"ia_prueba"}"""))
        assertTrue("La galería no lista el video", found.length() > 0)
        val media = found.getJSONObject(0).getString("media")
        assertEquals("image", call("media_preview", """{"media":"$media"}""").getString("type"))
        say("import_media", """{"media":["$media"]}""")
        say("add_background", """{"color":"#102040","duration":2}""")
        assertEquals(2, clips().length())
        val movieId = clips().getJSONObject(0).getLong("id")

        // Lote: varias capas, un solo deshacer; si algo falla no queda nada.
        say("batch", """{"operations":[
            {"tool":"add_text","arguments":{"text":"Uno\nDos","align":"LEFT","line_spacing":1.4,"start":0}},
            {"tool":"add_shape","arguments":{"shape":"RECT","width":0.5,"height":0.2,"corner":1}},
            {"tool":"add_shape","arguments":{"shape":"PHONE","start":0}}]}""")
        assertEquals(3, layers().length())
        say("undo")
        assertEquals(0, layers().length())
        assertTrue(runCatching {
            call("batch", """{"operations":[{"tool":"add_text","arguments":{"text":"x"}},{"tool":"delete","arguments":{"id":999999}}]}""")
        }.isFailure)
        assertEquals(0, layers().length())

        say("add_text", """{"text":"Animado","start":0,"duration":2}""")
        val text = lastLayer()
        say("set_keyframes", """{"id":$text,"keys":[{"time":0,"x":0.2,"scale":0.5,"ease":"OUT"},{"time":1,"x":0.8,"scale":2}]}""")
        assertEquals(2, layers().getJSONObject(0).getJSONArray("keyframes").length())
        say("duplicate", """{"id":$text,"start":1}""")
        say("reorder", """{"id":$text,"to":"front"}""")
        assertEquals(text, lastLayer())
        say("group", """{"ids":[$text,${layers().getJSONObject(0).getLong("id")}]}""")
        say("ungroup", """{"id":${lastLayer()}}""")
        assertEquals(2, layers().length())

        say("edit_clip", """{"id":$movieId,"zoom":1.5,"pan_x":0.1,"angle":5}""")
        assertEquals("image", call("see_frames", """{"from":0,"to":2,"step":0.5}""").getString("type"))
        assertEquals("image", call("safe_zones").getString("type"))
        say("set_ratio", """{"ratio":"WIDE"}""")
        assertEquals("WIDE", project().getString("ratio"))
        say("save_style", """{"name":"marca","id":${lastLayer()}}""")
        say("apply_style", """{"name":"marca","ids":[${lastLayer()}]}""")
        say("add_subtitles", """{"words":[{"text":"hola","start":0,"end":0.5},{"text":"mundo","start":0.5,"end":1}]}""")

        // Audio: la música sale de la galería y se procesa.
        say("add_sound", """{"sound":"BOOM","start":0}""")
        val sound = lastLayer()
        say("beats", """{"id":$sound}""")
        say("normalize_audio", """{"id":$sound}""")
        say("add_sound", """{"sound":"DING","start":0}""")
        say("duck", """{"music":$sound,"voice":${lastLayer()}}""")
        say("add_music", """{"media":"$media","start":0,"volume":0.5,"fade_in":0.2}""").let { assertTrue(it, it.contains("id")) }
        // La voz sintetizada depende de que el equipo traiga un motor: si no, tiene que avisar.
        runCatching { say("voiceover", """{"text":"hola","language":"en-US"}""") }
        assertTrue(runCatching { call("import_font", """{"url":"http://ejemplo.com/a.ttf","name":"a"}""") }.isFailure)

        val before = clips().length()
        say("speed_ramp", """{"id":$movieId,"from":1,"to":2,"steps":3}""")
        assertTrue(clips().length() > before)

        say("export", """{"resolution":"720p","fps":24}""")
        val limit = System.currentTimeMillis() + 240_000
        var status = org.json.JSONObject(say("get_status"))
        while (status.isNull("last_export") && System.currentTimeMillis() < limit) {
            Thread.sleep(1000)
            status = org.json.JSONObject(say("get_status"))
        }
        val last = status.getJSONObject("last_export")
        assertTrue("Falló la exportación: $last", last.getBoolean("ok"))
        assertTrue(last.getString("file").endsWith(".mp4"))
    }

    /** 3D: la vista previa, el cuadro suelto y el video exportado inclinan para el mismo lado. */
    @Test
    fun tresD() {
        val file = File(context.cacheDir, "azul.png")
        val plain = Bitmap.createBitmap(720, 1280, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(20, 90, 140)) }
        file.outputStream().use { plain.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val photo = Uri.fromFile(file).toString()
        fun blue(r: Int, g: Int, b: Int) = b > 90 && r < 80
        fun blue(c: Int) = blue(Color.red(c), Color.green(c), Color.blue(c))

        // Con el lado derecho alejado, la derecha queda negra; con la parte de arriba alejada, arriba.
        val sideways = Clip(1, photo, true, 600_000, 0, 1000, 720, 1280, tiltY = 60f)
        val back = Clip(2, photo, true, 600_000, 0, 1000, 720, 1280, tiltX = 60f)
        fun check(where: String, side: Bitmap, floor: Bitmap) {
            assertTrue("$where: izquierda", blue(side.getPixel(side.width * 3 / 10, side.height / 2)))
            assertFalse("$where: derecha", blue(side.getPixel(side.width * 85 / 100, side.height / 2)))
            assertFalse("$where: arriba", blue(floor.getPixel(floor.width / 2, floor.height * 2 / 10)))
            assertTrue("$where: abajo", blue(floor.getPixel(floor.width / 2, floor.height * 8 / 10)))
        }

        lateinit var vm: EditorViewModel
        instrumentation.runOnMainSync { vm = EditorViewModel(context.applicationContext as android.app.Application) }
        val project = Project(listOf(sideways, back))
        check("Cuadro", vm.frame(project, 500), vm.frame(project, 1500))

        // Capas con volumen y movimiento, y todos los efectos 3D: se tiene que poder exportar.
        val text = Layer(10, Kind.TEXT, 0, 2000, text = "3D", color = Color.YELLOW, depth = 1f,
            tiltY = Prop(35f), spin = Spin.FLOAT, animIn = Anim.FLIP, animOut = Anim.ROLL)
        val card = Layer(11, Kind.IMAGE, 0, 2000, uri = photo, depth = 0.5f, spin = Spin.SPIN_Y, y = Prop(0.75f))
        val effects = VideoFx.entries.filter { it.group == "3D" }
            .mapIndexed { i, f -> Layer(20L + i, Kind.FX, 2000L + i * 300, 300, videoFx = f) }
        val clips = listOf(sideways, back, Clip(3, photo, true, 600_000, 0, 2000, 720, 1280))
        val done = CountDownLatch(1)
        var error: String? = null
        instrumentation.runOnMainSync {
            Exporter(context, Renderer(context)).start(Project(clips, listOf(text, card) + effects), false) { error = it; done.countDown() }
        }
        assertTrue(done.await(240, TimeUnit.SECONDS))
        assertNull(error)

        // El video exportado sin capas, para mirar los píxeles.
        val flat = CountDownLatch(1)
        instrumentation.runOnMainSync {
            Exporter(context, Renderer(context)).start(project, false) { error = it; flat.countDown() }
        }
        assertTrue(flat.await(240, TimeUnit.SECONDS))
        assertNull(error)
        val movies = android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        context.contentResolver.query(movies, arrayOf("_id"), null, null, "_id DESC")!!.use { c ->
            assertTrue(c.moveToFirst())
            val r = android.media.MediaMetadataRetriever()
            r.setDataSource(context, android.content.ContentUris.withAppendedId(movies, c.getLong(0)))
            val closest = android.media.MediaMetadataRetriever.OPTION_CLOSEST
            check("Exportado", r.getFrameAtTime(500_000, closest)!!, r.getFrameAtTime(1_500_000, closest)!!)
            r.release()
        }

        // La IA puede pedir lo mismo por MCP.
        val tools = McpTools(vm, File(context.filesDir, "frames"))
        fun say(name: String, args: String) = tools.call(name, org.json.JSONObject(args)).getJSONObject(0).getString("text")
        say("create_project", """{"name":"3D por IA"}""")
        say("add_background", """{"color":"#145A8C"}""")
        say("add_text", """{"text":"Hola","depth":0.8,"depth_color":"#FF0000","tilt_y":30,"anim_3d":"SWING","speed_3d":2}""")
        say("add_effect", """{"effect":"FLOAT3D","speed":1.5}""")
        val made = org.json.JSONObject(say("get_project", "{}"))
        val layer = made.getJSONArray("layers").getJSONObject(0)
        assertEquals("SWING", layer.getString("anim_3d"))
        assertEquals(30.0, layer.getDouble("tilt_y"), 0.01)
        say("edit_clip", """{"id":${made.getJSONArray("clips").getJSONObject(0).getLong("id")},"tilt_x":25}""")
        assertTrue(say("get_project", "{}").contains("\"tilt_x\":25"))

        // La vista previa en pantalla, con los mismos dos clips.
        File(context.filesDir, "projects").deleteRecursively()
        Store(context).save(Entry(Info(9, "Prueba 3D"), Project(listOf(sideways))))
        ActivityScenario.launch(MainActivity::class.java).use {
            rule.onNodeWithText("Prueba 3D").performClick()
            rule.waitForIdle()
            Thread.sleep(1500)
            shot("30-video-inclinado")
            assertTrue("Vista previa: izquierda", previewHas(0.32f, 0.5f, ::blue))
            assertFalse("Vista previa: derecha", previewHas(0.87f, 0.5f, ::blue))
            rule.onNodeWithText("3D").performScrollTo().performClick()
            rule.onNodeWithText("Piso 3D").performScrollTo()
            shot("31-panel-3d")
        }
    }

    /** Cámara libre, avisos de textos, cuadros clave, audio y dirección fija. */
    @Test
    fun camaraRevisionYDireccionFija() {
        val photo = image()
        lateinit var vm: EditorViewModel
        instrumentation.runOnMainSync { vm = EditorViewModel(context.applicationContext as android.app.Application) }
        val tools = McpTools(vm, File(context.filesDir, "frames"))
        fun call(name: String, args: String = "{}") = tools.call(name, org.json.JSONObject(args))
        fun say(name: String, args: String = "{}") = call(name, args).getJSONObject(0).getString("text")

        // La foto tiene un círculo amarillo arriba: con la cámara mirando hacia allí queda en el centro.
        val base = Project(listOf(Clip(1, photo, true, 600_000, 0, 2000, 720, 1280)))
        val look = Layer(2, Kind.CAMERA, 0, 2000, y = Prop(300f / 1280), scale = Prop(2f))
        fun yellow(c: Int) = Color.red(c) > 180 && Color.green(c) > 180 && Color.blue(c) < 100
        assertFalse(yellow(vm.frame(base, 500).getPixel(360, 640)))
        val moved = base.copy(layers = listOf(look))
        assertTrue("La cámara no movió el video", yellow(vm.frame(moved, 500).getPixel(360, 640)))
        // Parallax: lo lejano se corre menos.
        val cam = Cam(0.7f, 0.5f, 1f, 0f, Tilt())
        assertTrue(cam.plane(2f).second < cam.plane(0f).second)

        val done = CountDownLatch(1)
        var error: String? = null
        instrumentation.runOnMainSync {
            val animated = look.copy(x = Prop(0.5f).addKey(0, 0.3f).addKey(1500, 0.7f), tiltY = Prop(15f))
            val far = Layer(3, Kind.STAR, 0, 2000, color = Color.WHITE, z = 1.5f)
            Exporter(context, Renderer(context)).start(base.copy(layers = listOf(far, animated)), false) { error = it; done.countDown() }
        }
        assertTrue(done.await(240, TimeUnit.SECONDS))
        assertNull(error)

        say("create_project", """{"name":"Revision"}""")
        say("add_background", """{"color":"#202040","duration":4}""")
        say("add_text", """{"text":"Un texto larguísimo que no entra ni de casualidad en la pantalla","start":0,"scale":2}""")
        val cut = say("check_layout")
        assertTrue(cut, cut.contains("se sale"))
        val id = org.json.JSONObject(say("get_project")).getJSONArray("layers").getJSONObject(0).getLong("id")
        say("edit_layer", """{"id":$id,"fit_width":0.7,"y":0.45}""")
        assertEquals("Sin problemas de textos", say("check_layout"))
        say("add_camera", """{"scale":1.2}""")
        say("batch", """{"operations":[{"tool":"add_subtitles","arguments":{"words":[{"text":"hola","start":0,"end":1}]}}]}""")
        say("add_sound", """{"sound":"BOOM","start":0}""")
        say("add_sound", """{"sound":"BOOM","start":0}""")
        val report = call("audio_report")
        assertEquals("image", report.getJSONObject(0).getString("type"))
        val levels = org.json.JSONObject(report.getJSONObject(1).getString("text"))
        assertTrue("No avisa sonidos pisados: $levels", levels.getJSONArray("overlapping_sounds").length() > 0)
        for (mode in listOf("smart", "onion", "grid"))
            assertEquals("image", call("see_frames", """{"mode":"$mode","size":240,"count":4}""").getJSONObject(0).getString("type"))

        // Dirección fija: con una clave inventada ngrok tiene que contestar que no, lo que prueba que arranca y sale a internet.
        val tunnel = Tunnel(context)
        assertTrue("Falta el programa de ngrok", tunnel.ngrok.exists())
        val ended = CountDownLatch(1)
        var why = ""
        ActivityScenario.launch(MainActivity::class.java).use {
            tunnel.start(8765, { why = "abrió $it"; ended.countDown() }, { why = it; ended.countDown() },
                TunnelMode.NGROK, "clave_inventada", "ejemplo.ngrok-free.app")
            val answered = ended.await(60, TimeUnit.SECONDS)
            tunnel.stop()
            assertTrue("ngrok no contestó", answered)
        }
        assertTrue("Respuesta de ngrok: $why", why.contains("ERR_NGROK") || why.contains("authtoken", true))
    }

    /** Cada efecto y cada fondo tiene que dibujar y cambiar algo; y el MCP los maneja. */
    @Test
    fun efectosYFondos() {
        lateinit var vm: EditorViewModel
        instrumentation.runOnMainSync { vm = EditorViewModel(context.applicationContext as android.app.Application) }
        val renderer = Renderer(context)
        fun draw(vararg layers: Layer, at: Long = 700): Bitmap {
            val b = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888)
            renderer.draw(android.graphics.Canvas(b), 360f, 640f, at, Project(layers = layers.toList()))
            return b
        }
        val star = Layer(1, Kind.STAR, 0, 3000, color = Color.WHITE)
        val plain = draw(star)
        // Los que con sus valores de fábrica no se notan en una imagen quieta.
        val quiet = setOf(FxType.STRETCH, FxType.DRAW, FxType.POSTERIZE, FxType.MOTION_BLUR, FxType.ECHO)
        val unchanged = FxType.entries.filter { !it.backdrop }.filter { type ->
            val same = draw(star.copy(effects = listOf(type.new()))).sameAs(plain)
            same && type !in quiet
        }
        assertEquals("Efectos que no cambian nada", emptyList<FxType>(), unchanged)
        for (type in FxType.entries.filter { it.backdrop }) {
            val out = draw(Layer(2, Kind.BACKDROP, 0, 3000, effects = listOf(type.new())))
            var painted = 0
            for (x in 0 until 360 step 6) for (y in 0 until 640 step 6) if (Color.alpha(out.getPixel(x, y)) > 0) painted++
            assertTrue("El fondo ${type.name} salió vacío", painted > 0)
        }
        // Máscara, mezcla, texto por letras y teñido con keyframes.
        val window = Layer(3, Kind.CIRCLE, 0, 3000)
        val inside = draw(Layer(2, Kind.BACKDROP, 0, 3000, matte = 3, effects = listOf(FxType.MESH.new())), window)
        assertEquals(0, Color.alpha(inside.getPixel(5, 5)))
        assertTrue(Color.alpha(inside.getPixel(180, 320)) > 200)
        draw(Layer(4, Kind.TEXT, 0, 3000, text = "Hola mundo", textAnim = TextAnim.LETTERS, tracking = 0.1f, blend = Blend.SCREEN))
        val red = FxType.TINT.new().copy(color = Color.RED)
        val tinted = draw(star.copy(effects = listOf(red))).getPixel(180, 320)
        assertTrue(Color.red(tinted) > 200 && Color.green(tinted) < 60)

        // Todo junto exporta, con una transición que mueve el video.
        val photo = image()
        val clips = listOf(Clip(10, photo, true, 600_000, 0, 1000, 720, 1280),
            Clip(11, photo, true, 600_000, 0, 1000, 720, 1280, transition = Transition.WHIP, transMs = 300))
        val layers = listOf(Layer(2, Kind.BACKDROP, 0, 2000, alpha = Prop(0.5f), effects = listOf(FxType.STRIPES.new())),
            star.copy(effects = listOf(FxType.GLOW.new(), FxType.MOTION_BLUR.new(), FxType.WIGGLE.new())))
        val done = CountDownLatch(1)
        var error: String? = null
        instrumentation.runOnMainSync {
            Exporter(context, Renderer(context)).start(Project(clips, layers), false) { error = it; done.countDown() }
        }
        assertTrue(done.await(300, TimeUnit.SECONDS))
        assertNull(error)

        val tools = McpTools(vm, File(context.filesDir, "frames"))
        fun say(name: String, args: String = "{}") = tools.call(name, org.json.JSONObject(args)).getJSONObject(0).getString("text")
        say("create_project", """{"name":"FX por IA"}""")
        say("add_background", """{"color":"#101020"}""")
        say("add_backdrop", """{"preset":"Tecnológico"}""")
        say("add_shape", """{"shape":"STAR"}""")
        val id = org.json.JSONObject(say("get_project")).getJSONArray("layers").let { it.getJSONObject(it.length() - 1).getLong("id") }
        say("layer_effect", """{"id":$id,"effect":"GLOW","color":"#FF00FF","params":{"intensity":[{"time":0,"value":0},{"time":2,"value":3}]}}""")
        say("layer_effect", """{"id":$id,"effect":"SQUEEZE","params":{"amount":0.8}}""")
        say("layer_effect", """{"id":$id,"index":1,"remove":true}""")
        assertTrue(say("get_project").contains("GLOW"))
        assertFalse(say("get_project").contains("SQUEEZE"))
        assertTrue(say("list_layer_effects").contains("MOTION_BLUR"))
    }
}

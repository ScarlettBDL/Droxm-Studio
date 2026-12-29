package com.droxm.studio

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/** Lo que el servidor le ofrece a la IA. */
interface McpHandler {
    fun tools(): JSONArray
    /** Contenido de la respuesta; si algo sale mal, lanza con un mensaje para la IA. */
    fun call(name: String, args: JSONObject): JSONArray
}

private const val MAX_BODY = 12 * 1024 * 1024

/**
 * Servidor MCP mínimo (Streamable HTTP, sin sesiones) en /mcp. Pide la clave en cada pedido.
 * Con [lan] apagado solo acepta conexiones desde el mismo celular.
 */
class McpServer(private val token: String, private val handler: McpHandler, lan: Boolean = false, port: Int = 8765) {
    private val socket = ServerSocket(port, 8, if (lan) null else InetAddress.getByName("127.0.0.1"))
    // Sin tope fijo: un túnel abre varias conexiones y alguna puede quedar esperando.
    private val pool = Executors.newCachedThreadPool()
    val port get() = socket.localPort

    init {
        thread(isDaemon = true, name = "mcp") {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: continue
                runCatching { pool.execute { serve(client) } }.onFailure { client.close() }
            }
        }
    }

    fun stop() {
        runCatching { socket.close() }
        pool.shutdownNow()
    }

    private fun InputStream.line(): String {
        val out = StringBuilder()
        while (out.length < 8192) {
            val c = read()
            if (c < 0 || c == '\n'.code) break
            if (c != '\r'.code) out.append(c.toChar())
        }
        return out.toString()
    }

    private fun InputStream.exactly(length: Int): ByteArray? {
        val out = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = read(out, read, length - read)
            if (n < 0) return null
            read += n
        }
        return out
    }

    /** Cuerpo en pedazos, como lo puede reenviar un túnel. */
    private fun InputStream.chunked(): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        while (true) {
            val size = line().substringBefore(';').trim().toIntOrNull(16) ?: return null
            if (size == 0) return out.toByteArray()
            if (size < 0 || size > MAX_BODY - out.size()) return null
            out.write(exactly(size) ?: return null)
            line()
        }
    }

    private fun serve(client: Socket) {
        runCatching {
            client.use { s ->
                s.soTimeout = 15_000
                val input = BufferedInputStream(s.getInputStream())
                val request = input.line().split(' ')
                val headers = HashMap<String, String>()
                while (headers.size < 64) {
                    val line = input.line()
                    if (line.isEmpty()) break
                    headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':').trim()
                }
                fun reply(status: String, body: String = "") {
                    val data = body.toByteArray()
                    val out = s.getOutputStream()
                    out.write(("HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${data.size}\r\n" +
                        "Connection: close\r\n\r\n").toByteArray())
                    out.write(data)
                    out.flush()
                    // Cerrar con datos sin leer corta la conexión y la respuesta se pierde.
                    s.shutdownOutput()
                    val rest = ByteArray(4096)
                    var left = MAX_BODY
                    while (left > 0) left -= input.read(rest).takeIf { it > 0 } ?: break
                }
                val method = request.getOrNull(0)
                val path = request.getOrNull(1).orEmpty().substringBefore('?')
                fun matches(value: String) = MessageDigest.isEqual(value.toByteArray(), token.toByteArray())
                // La clave puede ir en la dirección (conectores que no dejan poner encabezados) o en Authorization.
                val inPath = path.startsWith("/mcp/") && matches(path.removePrefix("/mcp/"))
                if (!inPath) {
                    // Fuera de /mcp se contesta "no existe", para no parecer un servidor con inicio de sesión.
                    if (path != "/mcp") return reply("404 Not Found")
                    // Una página web abierta en el celular no puede usar el servidor.
                    val origin = headers["origin"]
                    if (origin != null && !Regex("""https?://(localhost|127\.0\.0\.1)(:\d+)?""").matches(origin)) {
                        return reply("403 Forbidden")
                    }
                    if (!matches(headers["authorization"].orEmpty().removePrefix("Bearer ").trim())) return reply("401 Unauthorized")
                }
                if (method != "POST") return reply("405 Method Not Allowed")
                val body = if (headers["transfer-encoding"].equals("chunked", ignoreCase = true)) {
                    input.chunked() ?: return reply("400 Bad Request")
                } else {
                    val length = headers["content-length"]?.toIntOrNull() ?: return reply("411 Length Required")
                    if (length !in 0..MAX_BODY) return reply("413 Payload Too Large")
                    input.exactly(length) ?: return reply("400 Bad Request")
                }
                val message = runCatching { JSONObject(String(body)) }.getOrNull() ?: return reply("400 Bad Request")
                // Las notificaciones no llevan respuesta.
                if (!message.has("id") || !message.has("method")) return reply("202 Accepted")
                reply("200 OK", answer(message).toString())
            }
        }
    }

    private fun answer(message: JSONObject): JSONObject {
        val response = JSONObject().put("jsonrpc", "2.0").put("id", message.get("id"))
        val params = message.optJSONObject("params") ?: JSONObject()
        return when (message.getString("method")) {
            "initialize" -> response.put("result", JSONObject()
                .put("protocolVersion", params.optString("protocolVersion", "2025-06-18"))
                .put("capabilities", JSONObject().put("tools", JSONObject()))
                .put("serverInfo", JSONObject().put("name", "droxm-studio").put("version", "1.0"))
                .put("instructions", "Editor de video en un celular. Empezá con get_project. Los tiempos van en segundos; " +
                    "x e y van de 0 a 1 sobre la pantalla (0.5 es el centro). Para material del celular usá list_media e import_media. " +
                    "Para muchos cambios usá batch, y revisá el resultado con see_frames."))
            "ping" -> response.put("result", JSONObject())
            "tools/list" -> response.put("result", JSONObject().put("tools", handler.tools()))
            "tools/call" -> response.put("result", runCatching {
                JSONObject().put("content", handler.call(params.getString("name"), params.optJSONObject("arguments") ?: JSONObject()))
            }.getOrElse {
                JSONObject().put("isError", true)
                    .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", it.message ?: "Error")))
            })
            else -> response.put("error", JSONObject().put("code", -32601).put("message", "Método desconocido"))
        }
    }
}

/** Direcciones del celular en la red local. */
fun localAddresses(): List<String> = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback && it.name.startsWith("wlan") }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .mapNotNull { it.hostAddress }
}.getOrDefault(emptyList())

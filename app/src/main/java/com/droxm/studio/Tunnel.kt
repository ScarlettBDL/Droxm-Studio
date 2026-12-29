package com.droxm.studio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import java.io.File
import kotlin.concurrent.thread

/** Cómo se publica el servidor. Las dos fijas necesitan la cuenta del usuario. */
enum class TunnelMode(val label: String) { QUICK("Rápida"), NGROK("Fija con ngrok"), CLOUDFLARE("Fija con Cloudflare") }

/**
 * Túnel público hacia el servidor local. La dirección rápida (Cloudflare, sin cuenta) cambia cada vez que
 * se abre; las fijas no. Los programas viajan dentro de la app como librerías nativas.
 */
class Tunnel(private val context: Context) {
    private var process: Process? = null

    val binary get() = File(context.applicationInfo.nativeLibraryDir, "libcloudflared.so")

    val ngrok get() = File(context.applicationInfo.nativeLibraryDir, "libngroktun.so")

    /**
     * [onUrl] y [onEnd] llegan desde otro hilo. [onEnd] solo si se cortó sin que lo pidamos.
     * [token] es la clave de la cuenta y [host] la dirección fija (no se usan en la rápida).
     */
    fun start(port: Int, onUrl: (String) -> Unit, onEnd: (String) -> Unit,
              mode: TunnelMode = TunnelMode.QUICK, token: String = "", host: String = "") {
        stop()
        val program = if (mode == TunnelMode.NGROK) ngrok else binary
        require(program.exists()) { "Este celular no es compatible con el túnel (hace falta 64 bits)" }
        if (mode != TunnelMode.QUICK) require(token.isNotBlank()) { "Falta la clave de tu cuenta" }
        if (mode == TunnelMode.CLOUDFLARE) require(host.isNotBlank()) { "Falta la dirección que configuraste en Cloudflare" }
        val command = when (mode) {
            TunnelMode.QUICK -> listOf("tunnel", "--no-autoupdate", "--url", "http://127.0.0.1:$port")
            TunnelMode.NGROK -> listOf("$port", host)
            TunnelMode.CLOUDFLARE -> listOf("tunnel", "--no-autoupdate", "run")
        }
        val builder = ProcessBuilder(listOf(program.absolutePath) + command).redirectErrorStream(true)
        builder.environment()["HOME"] = context.filesDir.absolutePath
        // Las claves van por variables de entorno para que no se vean en la lista de procesos.
        if (mode == TunnelMode.NGROK) builder.environment()["NGROK_AUTHTOKEN"] = token
        if (mode == TunnelMode.CLOUDFLARE) builder.environment()["TUNNEL_TOKEN"] = token
        val started = builder.start()
        process = started
        current = this
        context.startForegroundService(Intent(context, TunnelService::class.java))
        thread(isDaemon = true, name = "tunel") {
            var last = ""
            var found = false
            runCatching {
                // Hay que seguir leyendo siempre: si no, el programa se traba al escribir.
                started.inputStream.bufferedReader().forEachLine { line ->
                    if (line.isNotBlank()) last = line
                    val url = when (mode) {
                        TunnelMode.QUICK -> ADDRESS.find(line)?.value
                        TunnelMode.NGROK -> line.takeIf { it.startsWith("URL ") }?.removePrefix("URL ")
                        TunnelMode.CLOUDFLARE -> "https://$host".takeIf { "Registered tunnel connection" in line }
                    }
                    if (!found && url != null) { found = true; onUrl(url) }
                }
            }
            if (process === started) {
                stop()
                onEnd(last.takeLast(200))
            }
        }
    }

    fun stop() {
        val old = process ?: return
        process = null
        old.destroy()
        context.stopService(Intent(context, TunnelService::class.java))
    }

    companion object {
        var current: Tunnel? = null
        private val ADDRESS = Regex("""https://(?!api\.)[a-z0-9-]+\.trycloudflare\.com""")
    }
}

/** Notificación fija mientras el túnel está abierto: sin esto Android congela la app en segundo plano. */
class TunnelService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("mcp", "Conexión con IA", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, "mcp")
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Droxm Studio conectado a la IA")
            .setContentText("Tocá para volver y apagarlo")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        return START_NOT_STICKY
    }

    private fun end() {
        Tunnel.current?.stop()
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) = end()

    /** Android 15 limita este tipo de servicio a unas horas por día. */
    override fun onTimeout(startId: Int, fgsType: Int) = end()
}

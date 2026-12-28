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

/**
 * Túnel público de Cloudflare hacia el servidor local, sin cuenta ni configuración.
 * La dirección cambia cada vez que se abre. El programa viaja dentro de la app como librería nativa.
 */
class Tunnel(private val context: Context) {
    private var process: Process? = null

    val binary get() = File(context.applicationInfo.nativeLibraryDir, "libcloudflared.so")

    /** [onUrl] y [onEnd] llegan desde otro hilo. [onEnd] solo si se cortó sin que lo pidamos. */
    fun start(port: Int, onUrl: (String) -> Unit, onEnd: (String) -> Unit) {
        stop()
        require(binary.exists()) { "Este celular no es compatible con el túnel (hace falta 64 bits)" }
        val builder = ProcessBuilder(binary.absolutePath, "tunnel", "--no-autoupdate", "--url", "http://127.0.0.1:$port")
            .redirectErrorStream(true)
        builder.environment()["HOME"] = context.filesDir.absolutePath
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
                    val url = ADDRESS.find(line)?.value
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

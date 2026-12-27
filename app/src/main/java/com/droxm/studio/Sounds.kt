package com.droxm.studio

import android.content.Context
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/** Sonidos generados en el celular: no hace falta descargar nada ni hay derechos de por medio. */
enum class Sound(val label: String, val seconds: Float) {
    WHOOSH("Whoosh", 0.7f), POP("Pop", 0.18f), CLICK("Click", 0.12f), DING("Ding", 1.1f), BOOM("Boom", 1f);

    fun file(context: Context): File {
        val out = File(File(context.filesDir, "sfx").apply { mkdirs() }, "$name.wav")
        if (out.exists()) return out
        val rate = 44100
        val n = (rate * seconds).toInt()
        val data = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN)
        data.put("RIFF".toByteArray()).putInt(36 + n * 2).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(n * 2)
        val random = Random(1)
        var smooth = 0f
        var phase = 0f
        for (i in 0 until n) {
            val t = i / rate.toFloat()
            val p = i / n.toFloat()
            fun tone(hz: Float): Float { phase += 2 * PI.toFloat() * hz / rate; return sin(phase) }
            val v = when (this) {
                WHOOSH -> {
                    smooth += (random.nextFloat() * 2 - 1 - smooth) * (0.02f + 0.25f * sin(p * PI.toFloat()))
                    smooth * sin(p * PI.toFloat()) * 1.8f
                }
                POP -> tone(300 + 900 * p) * exp(-t * 25)
                CLICK -> tone(2200f) * exp(-t * 90)
                DING -> (tone(1320f) + 0.4f * sin(phase * 2.76f)) * 0.7f * exp(-t * 4)
                BOOM -> tone(90 - 55 * p) * exp(-t * 3.5f)
            }
            data.putShort((v.coerceIn(-1f, 1f) * 28000).toInt().toShort())
        }
        out.writeBytes(data.array())
        return out
    }
}

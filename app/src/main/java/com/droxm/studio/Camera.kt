package com.droxm.studio

import android.graphics.Matrix
import kotlin.math.cos
import kotlin.math.sin

/**
 * Cámara libre: una capa que no se dibuja y mueve todo lo demás. [x], [y] es hacia dónde mira (0.5 = centro),
 * [zoom] cuánto se acerca, [turn] el giro y [tilt] la inclinación en 3D.
 */
data class Cam(val x: Float, val y: Float, val zoom: Float, val turn: Float, val tilt: Tilt) {
    /**
     * Acercamiento y corrimiento para un plano a [z] de distancia (0 = el del video; positivo, más lejos).
     * Lo lejano se mueve y crece menos que lo cercano.
     */
    fun plane(z: Float): Pair<Float, Float> {
        val d = z.coerceAtLeast(-0.8f)
        val scale = (1f + d) / (1f / zoom.coerceAtLeast(0.05f) + d).coerceAtLeast(0.05f)
        return scale to 1f / (1f + d)
    }

    /** Transformación en píxeles para dibujar una capa de la profundidad [z]. */
    fun matrix(z: Float, w: Float, h: Float): Matrix {
        val (scale, follow) = plane(z)
        return Matrix().apply {
            setTranslate(-w / 2 - (x - 0.5f) * w * follow, -h / 2 - (y - 0.5f) * h * follow)
            postScale(scale, scale)
            postRotate(turn)
            if (!tilt.flat) postConcat(tiltMatrix(tilt, w))
            postTranslate(w / 2, h / 2)
        }
    }

    /** Suma la cámara al movimiento del cuadro de video. [aspect] es alto/ancho. */
    fun apply(g: Geom, aspect: Float): Geom {
        val (scale, _) = plane(0f)
        val a = Math.toRadians(turn.toDouble())
        val c = cos(a).toFloat()
        val s = sin(a).toFloat()
        val px = (g.dx - (x - 0.5f)) * scale
        val py = (g.dy - (y - 0.5f)) * scale * aspect
        return Geom(g.scale * scale, px * c - py * s, (px * s + py * c) / aspect, g.turn + turn)
    }
}

fun Project.cameraAt(t: Long): Cam? {
    val l = layers.lastOrNull { it.kind == Kind.CAMERA && it.visibleAt(t) } ?: return null
    val at = t - l.startMs
    return Cam(l.x.at(at), l.y.at(at), l.scale.at(at), l.rotation.at(at), l.tiltAt(at))
}

/** La cámara mueve todo salvo los subtítulos y las capas fijadas a la pantalla. */
val Layer.followsCamera get() = !pinned && kind != Kind.SUBS && kind != Kind.CAMERA

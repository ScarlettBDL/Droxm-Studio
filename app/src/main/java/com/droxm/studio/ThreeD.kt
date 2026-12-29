package com.droxm.studio

import android.content.Context
import android.graphics.Matrix
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Animación 3D continua de una capa. */
enum class Spin(val label: String) { NONE("Quieta"), SPIN_Y("Girar"), SPIN_X("Voltereta"), SWING("Vaivén"), FLOAT("Flotar") }

/** Inclinación en grados ([x] > 0 aleja la parte de arriba, [y] > 0 aleja la derecha), escala y subida. */
data class Tilt(val x: Float = 0f, val y: Float = 0f, val scale: Float = 1f, val lift: Float = 0f) {
    val flat get() = x % 360f == 0f && y % 360f == 0f
    /** Falso cuando se está viendo la parte de atrás. */
    val facing get() = cos(x * RAD) * cos(y * RAD) >= 0f
}

private const val RAD = (PI / 180).toFloat()

/** Distancia de la cámara, en anchos de pantalla. */
const val FOCAL = 2.2f

/**
 * Proyección en perspectiva de un plano inclinado, centrada en el origen y con el eje Y hacia abajo.
 * [z] es cuánto queda el plano por detrás (para dar volumen); [width] es el ancho de la pantalla.
 */
fun tiltMatrix(tilt: Tilt, width: Float, z: Float = 0f): Matrix {
    val a = -tilt.x * RAD
    val b = -tilt.y * RAD
    val f = FOCAL * width
    return Matrix().apply {
        setValues(floatArrayOf(
            cos(b), 0f, z * sin(b),
            sin(a) * sin(b), cos(a), -z * cos(b) * sin(a),
            -sin(b) * cos(a) / f, sin(a) / f, 1f + z * cos(a) * cos(b) / f))
    }
}

/** Inclinación de una capa [local] ms después de que empieza, sin contar las animaciones de entrada y salida. */
fun Layer.tiltAt(local: Long): Tilt {
    var x = tiltX.at(local)
    var y = tiltY.at(local)
    var lift = 0f
    val s = local / 1000f * rate
    when (spin) {
        Spin.NONE -> Unit
        Spin.SPIN_Y -> y += (s * 180f) % 360f
        Spin.SPIN_X -> x += (s * 180f) % 360f
        Spin.SWING -> y += sin(s * PI.toFloat()) * 60f * spinAmount
        Spin.FLOAT -> {
            y += sin(s * 1.6f) * 30f * spinAmount
            x += sin(s * 1.1f + 1f) * 22f * spinAmount
            lift = sin(s * 2f) * 0.025f * spinAmount
        }
    }
    return Tilt(x, y, 1f, lift)
}

/** Inclinación del video en el instante [t]: la del clip más la de los efectos 3D activos. */
fun Project.tiltAt(clip: Clip, t: Long): Tilt {
    var x = clip.tiltX
    var y = clip.tiltY
    var scale = 1f
    for (l in layers) {
        if (l.kind != Kind.FX || !l.visibleAt(t) || l.videoFx.group != "3D") continue
        val a = l.amount
        val s = (t - l.startMs) / 1000f * l.rate
        when (l.videoFx) {
            VideoFx.FLIP3D -> y += (s * 240f * a) % 360f
            VideoFx.ROLL3D -> x += (s * 240f * a) % 360f
            VideoFx.SWING3D -> y += sin(s * PI.toFloat()) * 40f * a
            VideoFx.FLOAT3D -> {
                y += sin(s * 1.6f) * 24f * a
                x += sin(s * 1.1f + 1f) * 18f * a
                scale *= 1f - 0.1f * a
            }
            VideoFx.TILT3D -> { x += 40f * a; scale *= 1f + 0.12f * a }
            VideoFx.DOOR3D -> y += (1f - Ease.OUT.apply((s * 1.5f).coerceIn(0f, 1f))) * 100f * a
            else -> Unit
        }
    }
    val camera = cameraAt(t)?.tilt
    return Tilt(x + (camera?.x ?: 0f), y + (camera?.y ?: 0f), scale)
}

/** true si el clip que va de [from] a [to] necesita la proyección 3D al exportar. */
fun Project.uses3d(clip: Clip, from: Long, to: Long) = clip.tiltX != 0f || clip.tiltY != 0f ||
    layers.any { l -> l.kind == Kind.CAMERA && !l.hidden && l.startMs < to && l.endMs > from &&
        (l.tiltX.base != 0f || l.tiltY.base != 0f || l.tiltX.keys.isNotEmpty() || l.tiltY.keys.isNotEmpty() || l.spin != Spin.NONE) } ||
    layers.any { it.kind == Kind.FX && !it.hidden && it.videoFx.group == "3D" && it.startMs < to && it.endMs > from }

/** La misma proyección que [tiltMatrix], aplicada en la tarjeta gráfica al exportar. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class TiltEffect(private val tilt: (presentationTimeUs: Long) -> Tilt) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = TiltProgram(useHdr, tilt)
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class TiltProgram(useHdr: Boolean, private val tilt: (Long) -> Tilt) : BaseGlShaderProgram(useHdr, 1) {
    private val program = try {
        GlProgram(VERTEX, FRAGMENT).apply {
            setBufferAttribute("aPos", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
        }
    } catch (e: GlUtil.GlException) {
        throw VideoFrameProcessingException(e)
    }
    private var width = 1
    private var height = 1

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        width = inputWidth
        height = inputHeight
        return Size(inputWidth, inputHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            val t = tilt(presentationTimeUs)
            val forward = tiltMatrix(t, width.toFloat()).apply { preScale(t.scale, t.scale) }
            val inverse = Matrix()
            // De canto no se ve nada: todo negro.
            val visible = forward.invert(inverse)
            val m = FloatArray(9)
            inverse.getValues(m)
            if (!visible || abs(cos(t.x * RAD) * cos(t.y * RAD)) < 0.01f) { m.fill(0f); m[8] = -1f }
            program.use()
            program.setSamplerTexIdUniform("uTex", inputTexId, 0)
            program.setFloatsUniform("uRow0", floatArrayOf(m[0], m[1], m[2]))
            program.setFloatsUniform("uRow1", floatArrayOf(m[3], m[4], m[5]))
            program.setFloatsUniform("uRow2", floatArrayOf(m[6], m[7], m[8]))
            program.setFloatsUniform("uSize", floatArrayOf(width.toFloat(), height.toFloat()))
            program.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        try {
            program.delete()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }

    private companion object {
        const val VERTEX = """
            attribute vec4 aPos;
            varying vec2 vUv;
            void main() {
              gl_Position = aPos;
              vUv = aPos.xy * 0.5 + 0.5;
            }
        """
        const val FRAGMENT = """
            precision highp float;
            uniform sampler2D uTex;
            uniform vec3 uRow0;
            uniform vec3 uRow1;
            uniform vec3 uRow2;
            uniform vec2 uSize;
            varying vec2 vUv;
            void main() {
              vec3 p = vec3((vec2(vUv.x, 1.0 - vUv.y) - 0.5) * uSize, 1.0);
              float w = dot(uRow2, p);
              vec4 color = vec4(0.0, 0.0, 0.0, 1.0);
              if (w > 0.0) {
                vec2 q = vec2(dot(uRow0, p), dot(uRow1, p)) / w / uSize + 0.5;
                if (q.x >= 0.0 && q.x <= 1.0 && q.y >= 0.0 && q.y <= 1.0) color = texture2D(uTex, vec2(q.x, 1.0 - q.y));
              }
              gl_FragColor = color;
            }
        """
    }
}

package com.droxm.studio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Las pasadas de shader de un efecto en el momento [local]. [k] convierte medidas de 720p a píxeles. */
fun passesFor(e: Effect, local: Long, k: Float): List<Pass> {
    fun v(key: String) = e.at(key, local)
    fun rad(deg: Float) = deg * PI.toFloat() / 180f
    fun four(a: Float = 0f, b: Float = 0f, c: Float = 0f, d: Float = 0f) = floatArrayOf(a, b, c, d)
    fun one(name: String, p: FloatArray, q: FloatArray = FloatArray(4)) = listOf(Pass(name, p, q, e.color, e.color2))
    fun gauss(radius: Float) = listOf(Pass("blur", four(radius, 0f)), Pass("blur", four(0f, radius)))
    return when (e.type) {
        FxType.BLUR -> gauss(v("radius") * k)
        FxType.BLUR_DIR -> {
            val a = rad(v("angle"))
            one("blur", four(cos(a) * v("radius") * k, sin(a) * v("radius") * k, 1f))
        }
        FxType.BLUR_ZOOM -> one("zoomblur", four(v("amount")))
        FxType.GLOW -> gauss(v("radius") * k) + Pass("glow", four(v("intensity"), v("tint")), color = e.color)
        FxType.RGB -> {
            val a = rad(v("angle"))
            val jump = 1f + v("shake") * sin(local / 37f)
            one("rgb", four(cos(a) * v("amount") * k * jump, sin(a) * v("amount") * k * jump))
        }
        FxType.TINT -> one("tint", four(v("amount")))
        FxType.GRADIENT -> one("gradient", four(v("amount"), rad(v("angle"))))
        FxType.STROKE -> one("stroke", four(v("width") * k))
        FxType.LONG_SHADOW -> {
            val a = rad(v("angle"))
            one("longshadow", four(cos(a) * v("length") * k, sin(a) * v("length") * k, v("opacity")))
        }
        FxType.TILE -> one("tile", four(v("mirror"), v("size"), v("x"), v("y")))
        FxType.WAVES -> one("waves", four(v("amplitude") * k, v("length") * k, v("speed")))
        FxType.TURBULENCE -> one("turbulence", four(v("amount") * k, v("size") * k, v("speed")))
        FxType.BULGE -> one("bulge", four(v("amount"), v("radius")))
        FxType.SWIRL -> one("swirl", four(rad(v("angle")), v("radius")))
        FxType.MIRROR -> one("mirror", four(rad(v("angle"))))
        FxType.KALEIDO -> one("kaleido", four(v("segments").toInt().coerceAtLeast(2).toFloat(), rad(v("angle")) + local / 1000f * v("speed") * 0.3f))
        FxType.WIPE -> one("wipe", four(v("progress"), rad(v("angle")), v("soft")))
        FxType.MESH -> one("mesh", four(v("speed"), v("size")))
        FxType.RADIAL -> one("radial", four(v("size"), v("x"), v("y")))
        FxType.NOISE -> one("noise", four(v("speed"), v("size")))
        FxType.BLOBS -> one("blobs", four(v("speed"), v("size"), v("backdrop")))
        FxType.FLOOR -> one("floor", four(v("speed"), v("size"), v("width") * k, v("backdrop")))
        FxType.PARTICLES -> one("particles", four(v("speed"), v("size"), v("density"), v("backdrop")))
        FxType.RAYS -> one("rays", four(v("speed"), v("size"), v("intensity"), v("backdrop")))
        FxType.STRIPES -> one("stripes", four(v("size") * k, v("width"), rad(v("angle")), v("speed")), four(v("backdrop")))
        FxType.GRID -> one("grid", four(v("size") * k, v("width") * k, rad(v("angle")), v("speed")), four(v("backdrop")))
        FxType.GRAIN_BG -> one("grain", four(v("amount"), v("size") * k))
        FxType.VIGNETTE_BG -> one("vignette", four(v("amount"), v("size")))
        else -> emptyList()
    }
}

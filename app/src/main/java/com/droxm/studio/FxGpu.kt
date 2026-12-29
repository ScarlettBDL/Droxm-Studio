package com.droxm.studio

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Una pasada de shader. [p] y [q] son números libres de cada efecto. */
class Pass(val shader: String, val p: FloatArray = FloatArray(4), val q: FloatArray = FloatArray(4),
           val color: Int = 0, val color2: Int = 0)

/**
 * Filtros de imagen en la tarjeta gráfica, en un hilo propio con su contexto: sirve igual desde la vista
 * previa y desde la exportación sin tocar el contexto de ninguna.
 * Las coordenadas van como en la imagen: (0,0) arriba a la izquierda.
 */
object FxGpu {
    private val handler by lazy { Handler(HandlerThread("fx-gpu").apply { start() }.looper) }
    private var ready = false
    private val programs = HashMap<String, Int>()
    private val textures = IntArray(3)
    private val frames = IntArray(2)
    private var width = 0
    private var height = 0
    private val quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

    /** Devuelve [source] con las pasadas aplicadas. [box] es la caja de la capa (centro y medio tamaño, en píxeles). */
    fun apply(source: Bitmap, passes: List<Pass>, seconds: Float, box: FloatArray): Bitmap {
        if (passes.isEmpty()) return source
        var out: Bitmap? = null
        var error: Throwable? = null
        val done = java.util.concurrent.CountDownLatch(1)
        handler.post {
            try {
                out = run(source, passes, seconds, box)
            } catch (e: Throwable) {
                error = e
            } finally {
                done.countDown()
            }
        }
        done.await()
        error?.let { throw IllegalStateException("Falló un efecto: ${it.message}", it) }
        return out!!
    }

    private fun setup() {
        if (ready) return
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "EGL" }
        val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
        val count = IntArray(1)
        EGL14.eglChooseConfig(display, intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE), 0, configs, 0, 1, count, 0)
        check(count[0] > 0) { "EGL sin configuración" }
        val context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        val surface = EGL14.eglCreatePbufferSurface(display, configs[0],
            intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, surface, surface, context)) { "EGL sin contexto" }
        GLES20.glGenTextures(3, textures, 0)
        for (t in textures) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        }
        GLES20.glGenFramebuffers(2, frames, 0)
        ready = true
    }

    private fun program(name: String): Int = programs.getOrPut(name) {
        fun compile(type: Int, code: String): Int {
            val id = GLES20.glCreateShader(type)
            GLES20.glShaderSource(id, code)
            GLES20.glCompileShader(id)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(id, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "$name: ${GLES20.glGetShaderInfoLog(id)}" }
            return id
        }
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, compile(GLES20.GL_VERTEX_SHADER, VERTEX))
        GLES20.glAttachShader(program, compile(GLES20.GL_FRAGMENT_SHADER, HEADER + SHADERS.getValue(name)))
        GLES20.glBindAttribLocation(program, 0, "aPos")
        GLES20.glLinkProgram(program)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "$name: ${GLES20.glGetProgramInfoLog(program)}" }
        program
    }

    private fun run(source: Bitmap, passes: List<Pass>, seconds: Float, box: FloatArray): Bitmap {
        setup()
        val w = source.width
        val h = source.height
        if (w != width || h != height) {
            for (i in 0..1) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[i + 1])
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, frames[i])
                GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, textures[i + 1], 0)
            }
            width = w
            height = h
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[0])
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, source, 0)
        GLES20.glViewport(0, 0, w, h)
        var input = textures[0]
        // Entrada de la última vez que un efecto empezó, para los de varias pasadas.
        var original = textures[0]
        passes.forEachIndexed { i, pass ->
            val target = i % 2
            val program = program(pass.shader)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, frames[target])
            GLES20.glUseProgram(program)
            fun at(name: String) = GLES20.glGetUniformLocation(program, name)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, input)
            GLES20.glUniform1i(at("uTex"), 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, original)
            GLES20.glUniform1i(at("uOrig"), 1)
            GLES20.glUniform2f(at("uSize"), w.toFloat(), h.toFloat())
            GLES20.glUniform1f(at("uTime"), seconds)
            GLES20.glUniform4fv(at("uBox"), 1, box, 0)
            GLES20.glUniform4fv(at("uP"), 1, pass.p, 0)
            GLES20.glUniform4fv(at("uQ"), 1, pass.q, 0)
            fun color(name: String, c: Int) = GLES20.glUniform3f(at(name), (c shr 16 and 255) / 255f, (c shr 8 and 255) / 255f, (c and 255) / 255f)
            color("uColor", pass.color)
            color("uColor2", pass.color2)
            GLES20.glEnableVertexAttribArray(0)
            GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, quad)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            input = textures[target + 1]
        }
        val pixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
        check(GLES20.glGetError() == GLES20.GL_NO_ERROR) { "OpenGL" }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(pixels) }
    }

    private const val VERTEX = """
        attribute vec2 aPos;
        varying vec2 vUv;
        void main() {
          vUv = aPos * 0.5 + 0.5;
          gl_Position = vec4(aPos, 0.0, 1.0);
        }
    """

    private const val HEADER = """
        precision highp float;
        uniform sampler2D uTex;
        uniform sampler2D uOrig;
        uniform vec2 uSize;
        uniform float uTime;
        uniform vec4 uBox;
        uniform vec4 uP;
        uniform vec4 uQ;
        uniform vec3 uColor;
        uniform vec3 uColor2;
        varying vec2 vUv;
        vec4 px(vec2 p) {
          vec2 uv = p / uSize;
          if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) return vec4(0.0);
          return texture2D(uTex, uv);
        }
        vec2 turn(vec2 v, float a) { float c = cos(a), s = sin(a); return vec2(v.x * c - v.y * s, v.x * s + v.y * c); }
        float hash(vec2 p) { p = fract(p * vec2(0.3183099, 0.3678794)); p += dot(p, p.yx + 19.19); return fract((p.x + p.y) * p.x * 43.758); }
        float noise(vec2 p) {
          vec2 i = floor(p), f = fract(p);
          f = f * f * (3.0 - 2.0 * f);
          return mix(mix(hash(i), hash(i + vec2(1.0, 0.0)), f.x), mix(hash(i + vec2(0.0, 1.0)), hash(i + vec2(1.0, 1.0)), f.x), f.y);
        }
        float along(vec2 p, float angle) {
          vec2 d = vec2(cos(angle), sin(angle));
          float half_ = abs(d.x) * uBox.z + abs(d.y) * uBox.w;
          return dot(p - uBox.xy, d) / max(2.0 * half_, 1.0) + 0.5;
        }
        vec4 over(vec4 top, vec4 bottom) { return top + bottom * (1.0 - top.a); }
    """

    /** uP y uQ se explican en [passesFor]. */
    private val SHADERS = mapOf(
        "blur" to """
            void main() {
              vec2 p = vUv * uSize;
              vec4 sum = vec4(0.0); float total = 0.0;
              for (int i = -12; i <= 12; i++) {
                float k = float(i) / 12.0;
                float weight = exp(-k * k * mix(3.0, 0.3, uP.z));
                sum += px(p + uP.xy * k) * weight; total += weight;
              }
              gl_FragColor = sum / total;
            }""",
        "zoomblur" to """
            void main() {
              vec2 d = vUv * uSize - uBox.xy;
              vec4 sum = vec4(0.0);
              for (int i = 0; i < 24; i++) sum += px(uBox.xy + d * (1.0 - uP.x * 0.3 * float(i) / 23.0));
              gl_FragColor = sum / 24.0;
            }""",
        "glow" to """
            void main() {
              vec4 base = texture2D(uOrig, vUv);
              vec4 soft = texture2D(uTex, vUv);
              vec4 glow = clamp(vec4(mix(soft.rgb, uColor * soft.a, uP.y), soft.a) * uP.x, 0.0, 1.0);
              vec4 lit = over(base, glow);
              gl_FragColor = clamp(lit + glow * 0.3 * base.a, 0.0, 1.0) * vec4(1.0);
              gl_FragColor.rgb = min(gl_FragColor.rgb, vec3(gl_FragColor.a));
            }""",
        "rgb" to """
            void main() {
              vec2 p = vUv * uSize;
              vec4 r = px(p + uP.xy), g = px(p), b = px(p - uP.xy);
              gl_FragColor = vec4(r.r, g.g, b.b, max(g.a, max(r.a, b.a)));
            }""",
        "tint" to """
            void main() {
              vec4 c = texture2D(uTex, vUv);
              gl_FragColor = vec4(mix(c.rgb, uColor * c.a, uP.x), c.a);
            }""",
        "gradient" to """
            void main() {
              vec4 c = texture2D(uTex, vUv);
              vec3 g = mix(uColor, uColor2, clamp(along(vUv * uSize, uP.y), 0.0, 1.0));
              gl_FragColor = vec4(mix(c.rgb, g * c.a, uP.x), c.a);
            }""",
        "stroke" to """
            void main() {
              vec2 p = vUv * uSize;
              vec4 c = px(p);
              float a = 0.0;
              for (int i = 0; i < 24; i++) {
                float t = float(i) * 0.261799;
                vec2 d = vec2(cos(t), sin(t));
                a = max(a, px(p + d * uP.x).a);
                a = max(a, px(p + d * uP.x * 0.5).a);
              }
              gl_FragColor = over(c, vec4(uColor * a, a));
            }""",
        "longshadow" to """
            void main() {
              vec2 p = vUv * uSize;
              vec4 c = px(p);
              float a = 0.0;
              for (int i = 1; i <= 48; i++) a = max(a, px(p - uP.xy * float(i) / 48.0).a);
              a *= uP.z;
              gl_FragColor = over(c, vec4(uColor * a, a));
            }""",
        "tile" to """
            void main() {
              vec2 size = max(uBox.zw * 2.0, vec2(2.0));
              vec2 q = (vUv * uSize - uBox.xy) / (size * uP.y) + 0.5 - uP.zw;
              vec2 cell = floor(q);
              vec2 f = fract(q);
              if (uP.x > 0.5) f = mix(f, 1.0 - f, mod(cell, 2.0));
              gl_FragColor = px(uBox.xy + (f - 0.5) * size * 0.998);
            }""",
        "waves" to """
            void main() {
              vec2 p = vUv * uSize;
              p.x += sin(p.y / uP.y * 6.28318 + uTime * uP.z * 4.0) * uP.x;
              gl_FragColor = px(p);
            }""",
        "turbulence" to """
            void main() {
              vec2 p = vUv * uSize;
              vec2 n = p / uP.y + vec2(uTime * uP.z, uTime * uP.z * 0.7);
              p += (vec2(noise(n), noise(n + 37.0)) - 0.5) * 2.0 * uP.x;
              gl_FragColor = px(p);
            }""",
        "bulge" to """
            void main() {
              vec2 d = vUv * uSize - uBox.xy;
              float r = length(d) / max(max(uBox.z, uBox.w) * uP.y, 1.0);
              if (r < 1.0) d *= mix(1.0, pow(max(r, 0.001), uP.x * 0.9), 1.0 - r * r);
              gl_FragColor = px(uBox.xy + d);
            }""",
        "swirl" to """
            void main() {
              vec2 d = vUv * uSize - uBox.xy;
              float r = length(d) / max(max(uBox.z, uBox.w) * uP.y, 1.0);
              if (r < 1.0) d = turn(d, uP.x * (1.0 - r) * (1.0 - r));
              gl_FragColor = px(uBox.xy + d);
            }""",
        "mirror" to """
            void main() {
              vec2 d = vUv * uSize - uBox.xy;
              vec2 n = vec2(cos(uP.x), sin(uP.x));
              float side = dot(d, n);
              if (side > 0.0) d -= 2.0 * side * n;
              gl_FragColor = px(uBox.xy + d);
            }""",
        "kaleido" to """
            void main() {
              vec2 d = vUv * uSize - uBox.xy;
              float slice = 6.28318 / uP.x;
              float a = atan(d.y, d.x) - uP.y;
              a = mod(a, slice);
              a = abs(a - slice * 0.5);
              gl_FragColor = px(uBox.xy + vec2(cos(a), sin(a)) * length(d));
            }""",
        "wipe" to """
            void main() {
              float t = along(vUv * uSize, uP.y);
              float edge = uP.x * (1.0 + 2.0 * uP.z);
              gl_FragColor = texture2D(uTex, vUv) * (1.0 - smoothstep(edge - 2.0 * uP.z - 0.002, edge, t));
            }""",
        "mesh" to """
            void main() {
              vec2 p = vUv * vec2(1.0, uSize.y / uSize.x);
              float t = uTime * uP.x * 0.5, h = uSize.y / uSize.x;
              vec3 c3 = uColor.brg, c4 = mix(uColor2.gbr, uColor, 0.35);
              vec2 a = vec2(0.25 + 0.2 * sin(t), (0.2 + 0.12 * cos(t * 1.3)) * h);
              vec2 b = vec2(0.8 + 0.15 * cos(t * 0.9), (0.35 + 0.15 * sin(t * 1.1)) * h);
              vec2 c = vec2(0.3 + 0.2 * cos(t * 1.2 + 2.0), (0.75 + 0.12 * sin(t * 0.8)) * h);
              vec2 d = vec2(0.75 + 0.18 * sin(t * 0.7 + 4.0), (0.85 + 0.1 * cos(t)) * h);
              float k = 2.0 / uP.y;
              float wa = exp(-distance(p, a) * k * 2.0), wb = exp(-distance(p, b) * k * 2.0);
              float wc = exp(-distance(p, c) * k * 2.0), wd = exp(-distance(p, d) * k * 2.0);
              vec3 color = (uColor * wa + uColor2 * wb + c3 * wc + c4 * wd) / (wa + wb + wc + wd);
              gl_FragColor = over(vec4(color, 1.0), texture2D(uTex, vUv));
            }""",
        "radial" to """
            void main() {
              float d = distance(vUv * uSize, uP.yz * uSize) / (max(uSize.x, uSize.y) * 0.65 * uP.x);
              gl_FragColor = over(vec4(mix(uColor, uColor2, smoothstep(0.0, 1.0, d)), 1.0), texture2D(uTex, vUv));
            }""",
        "noise" to """
            void main() {
              vec2 p = vUv * uSize / uSize.x * 3.0 / uP.y;
              float t = uTime * uP.x * 0.25;
              float v = 0.0, a = 0.55;
              vec2 q = p + vec2(noise(p + t), noise(p - t + 5.0));
              for (int i = 0; i < 4; i++) { v += a * noise(q + t * float(i)); q *= 2.03; a *= 0.5; }
              gl_FragColor = over(vec4(mix(uColor, uColor2, smoothstep(0.25, 0.75, v)), 1.0), texture2D(uTex, vUv));
            }""",
        "blobs" to """
            void main() {
              vec2 p = vUv * uSize / uSize.x;
              float h = uSize.y / uSize.x, field = 0.0;
              for (int i = 0; i < 6; i++) {
                float k = float(i) + 1.0;
                vec2 c = vec2(0.5 + 0.42 * sin(uTime * uP.x * (0.2 + 0.07 * k) + k * 2.1), h * (0.5 + 0.42 * cos(uTime * uP.x * (0.15 + 0.05 * k) + k)));
                field += pow(0.14 * uP.y / max(distance(p, c), 0.001), 2.0);
              }
              float m = smoothstep(0.7, 1.4, field);
              gl_FragColor = over(over(vec4(uColor * m, m), vec4(uColor2 * uP.z, uP.z)), texture2D(uTex, vUv));
            }""",
        "floor" to """
            void main() {
              vec2 p = vUv * uSize;
              float horizon = uSize.y * 0.55;
              float m = 0.0;
              if (p.y > horizon) {
                float depth = uSize.x * 0.5 / (p.y - horizon);
                float x = (p.x - uSize.x * 0.5) * depth / uSize.x * 6.0 / uP.y;
                float z = (depth * 3.0 + uTime * uP.x) / uP.y;
                float wx = uP.z * depth * 6.0 / uP.y / uSize.x;
                float wz = uP.z * depth * depth * 6.0 / uP.y / uSize.x;
                float lx = 1.0 - smoothstep(wx, wx * 2.0, abs(fract(x + 0.5) - 0.5));
                float lz = 1.0 - smoothstep(wz, wz * 2.0, abs(fract(z + 0.5) - 0.5));
                m = max(lx, lz) * smoothstep(0.0, uSize.y * 0.12, p.y - horizon);
              }
              float glow = exp(-abs(p.y - horizon) / (uSize.y * 0.04)) * 0.6;
              m = clamp(m + glow, 0.0, 1.0);
              gl_FragColor = over(over(vec4(uColor * m, m), vec4(uColor2 * uP.w, uP.w)), texture2D(uTex, vUv));
            }""",
        "particles" to """
            void main() {
              vec2 p = vUv * uSize / uSize.x;
              float m = 0.0;
              for (int i = 0; i < 3; i++) {
                float depth = float(i) + 1.0;
                vec2 q = p * (5.0 + 4.0 * depth);
                q.y += uTime * uP.x * (1.6 - 0.35 * depth) * 2.0;
                q.x += sin(uTime * 0.4 + depth) * 0.3;
                vec2 cell = floor(q);
                if (hash(cell + depth * 17.0) < uP.z) {
                  vec2 at = vec2(hash(cell + 3.1), hash(cell + 7.7)) * 0.6 + 0.2;
                  float r = 0.09 * uP.y * (1.0 - 0.18 * depth);
                  m = max(m, (1.0 - smoothstep(r * 0.4, r, distance(fract(q), at))) * (1.15 - 0.3 * depth));
                }
              }
              m = clamp(m, 0.0, 1.0);
              gl_FragColor = over(over(vec4(uColor * m, m), vec4(uColor2 * uP.w, uP.w)), texture2D(uTex, vUv));
            }""",
        "rays" to """
            void main() {
              vec2 d = vUv * uSize - vec2(uSize.x * 0.5, -uSize.y * 0.05);
              float a = atan(d.y, d.x);
              float v = 0.5 + 0.5 * sin(a * uP.y * 2.0 + uTime * uP.x);
              v *= 0.5 + 0.5 * sin(a * uP.y * 3.7 - uTime * uP.x * 0.6);
              float m = clamp(v * uP.z * exp(-length(d) / (uSize.y * 0.9)) * 2.0, 0.0, 1.0);
              gl_FragColor = over(over(vec4(uColor * m, m), vec4(uColor2 * uP.w, uP.w)), texture2D(uTex, vUv));
            }""",
        "stripes" to """
            void main() {
              vec2 p = turn(vUv * uSize - uSize * 0.5, -uP.z);
              float f = fract(p.x / uP.x + uTime * uP.w * 0.25);
              float e = 1.5 / uP.x;
              float m = smoothstep(0.0, e, f) * (1.0 - smoothstep(uP.y - e, uP.y, f));
              gl_FragColor = over(over(vec4(uColor * m, m), vec4(uColor2 * uQ.x, uQ.x)), texture2D(uTex, vUv));
            }""",
        "grid" to """
            void main() {
              vec2 p = turn(vUv * uSize - uSize * 0.5, -uP.z) + vec2(0.0, -uTime * uP.w * uP.x * 0.25);
              vec2 g = abs(fract(p / uP.x + 0.5) - 0.5) * uP.x;
              float m = 1.0 - smoothstep(uP.y * 0.5, uP.y * 0.5 + 1.0, min(g.x, g.y));
              gl_FragColor = over(over(vec4(uColor * m, m), vec4(uColor2 * uQ.x, uQ.x)), texture2D(uTex, vUv));
            }""",
        "grain" to """
            void main() {
              vec4 base = texture2D(uTex, vUv);
              float v = hash(floor(vUv * uSize / uP.y) + floor(uTime * 24.0) * 13.7);
              float a = abs(v - 0.5) * 2.0 * uP.x;
              gl_FragColor = over(vec4(vec3(step(0.5, v)) * a, a), base);
            }""",
        "vignette" to """
            void main() {
              vec4 base = texture2D(uTex, vUv);
              float d = distance(vUv, vec2(0.5)) * 1.41421;
              float a = smoothstep(uP.y, 1.0, d) * uP.x;
              gl_FragColor = over(vec4(uColor * a, a), base);
            }""",
    )
}

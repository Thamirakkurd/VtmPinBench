package com.terrasync.vtmbench

import android.graphics.*
import android.opengl.GLES20
import android.opengl.GLUtils
import org.oscim.core.MercatorProjection
import org.oscim.core.Tile
import org.oscim.layers.Layer
import org.oscim.map.Map
import org.oscim.renderer.GLViewport
import org.oscim.renderer.LayerRenderer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin

data class BenchPin(val lat: Double, val lng: Double, val status: Int) // 0=done, 1=issue, 2=pending

class GpuPinLayer(
    map: Map,
    private val density: Float,
    private val onFrame: (zoom: Double, fps: Int) -> Unit
) : Layer(map) {

    @Volatile private var pendingPins: List<BenchPin>? = null
    @Volatile var pinCount: Int = 0
        private set

    init {
        mRenderer = PinGlRenderer()
    }

    fun setPins(pins: List<BenchPin>) {
        pendingPins = pins
        pinCount = pins.size
        mMap.updateMap(true)
    }

    private inner class PinGlRenderer : LayerRenderer() {
        private var program = 0
        private var vbo = 0
        private var texId = 0
        private var vertexCount = 0
        private var originX = 0.0
        private var originY = 0.0

        private var aRelPos = 0
        private var aCorner = 0
        private var aUv = 0
        private var uCamRel = 0
        private var uWorldPx = 0
        private var uRot = 0
        private var uHalfScreen = 0
        private var uPinSize = 0
        private var uTex = 0

        private var frames = 0
        private var lastFpsTime = System.nanoTime()
        private var lastFps = 0

        override fun update(v: GLViewport) {
            if (!isReady) {
                initGl()
                isReady = true
            }
            val next = pendingPins
            if (next != null) {
                pendingPins = null
                uploadPins(next)
            }
        }

        private fun initGl() {
            val vs = """
                attribute vec2 a_relPos;
                attribute vec2 a_corner;
                attribute vec2 a_uv;
                uniform vec2 u_camRel;
                uniform float u_worldPx;
                uniform vec2 u_rot;
                uniform vec2 u_halfScreen;
                uniform vec2 u_pinSize;
                varying vec2 v_uv;
                void main() {
                    vec2 d = (a_relPos - u_camRel) * u_worldPx;
                    vec2 r = vec2(d.x * u_rot.x - d.y * u_rot.y, d.x * u_rot.y + d.y * u_rot.x);
                    vec2 px = r + a_corner * u_pinSize;
                    gl_Position = vec4(px.x / u_halfScreen.x, -px.y / u_halfScreen.y, 0.0, 1.0);
                    v_uv = a_uv;
                }
            """.trimIndent()
            val fs = """
                precision mediump float;
                uniform sampler2D u_tex;
                varying vec2 v_uv;
                void main() {
                    vec4 c = texture2D(u_tex, v_uv);
                    if (c.a < 0.05) discard;
                    gl_FragColor = c;
                }
            """.trimIndent()

            fun compile(type: Int, src: String): Int {
                val sh = GLES20.glCreateShader(type)
                GLES20.glShaderSource(sh, src)
                GLES20.glCompileShader(sh)
                return sh
            }
            val vsh = compile(GLES20.GL_VERTEX_SHADER, vs)
            val fsh = compile(GLES20.GL_FRAGMENT_SHADER, fs)
            program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, vsh)
            GLES20.glAttachShader(program, fsh)
            GLES20.glLinkProgram(program)
            GLES20.glDeleteShader(vsh)
            GLES20.glDeleteShader(fsh)

            aRelPos = GLES20.glGetAttribLocation(program, "a_relPos")
            aCorner = GLES20.glGetAttribLocation(program, "a_corner")
            aUv = GLES20.glGetAttribLocation(program, "a_uv")
            uCamRel = GLES20.glGetUniformLocation(program, "u_camRel")
            uWorldPx = GLES20.glGetUniformLocation(program, "u_worldPx")
            uRot = GLES20.glGetUniformLocation(program, "u_rot")
            uHalfScreen = GLES20.glGetUniformLocation(program, "u_halfScreen")
            uPinSize = GLES20.glGetUniformLocation(program, "u_pinSize")
            uTex = GLES20.glGetUniformLocation(program, "u_tex")

            val ids = IntArray(1)
            GLES20.glGenBuffers(1, ids, 0)
            vbo = ids[0]

            GLES20.glGenTextures(1, ids, 0)
            texId = ids[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            val atlas = buildTeardropAtlas()
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, atlas, 0)
            atlas.recycle()
        }

        private fun buildTeardropAtlas(): Bitmap {
            val w = 96
            val h = 120
            val bmp = Bitmap.createBitmap(w * 3, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val colors = intArrayOf(
                Color.parseColor("#2E8B47"), // 0: Done (Green)
                Color.parseColor("#7E22CE"), // 1: Issue (Purple)
                Color.parseColor("#DC2626")  // 2: Pending (Red)
            )
            val fill = Paint(Paint.ANTI_ALIAS_FLAG)
            val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                color = Color.WHITE
                strokeWidth = 5f
            }
            val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

            for (i in 0..2) {
                val cx = i * w + w * 0.5f
                val cy = h * 0.36f
                val r = w * 0.36f
                val path = Path().apply {
                    addCircle(cx, cy, r, Path.Direction.CW)
                    moveTo(cx - r * 0.85f, cy + r * 0.45f)
                    lineTo(cx, h - 8f)
                    lineTo(cx + r * 0.85f, cy + r * 0.45f)
                    close()
                }
                fill.color = colors[i]
                canvas.drawPath(path, fill)
                canvas.drawPath(path, stroke)
                canvas.drawCircle(cx, cy, r * 0.36f, dot)
            }
            return bmp
        }

        private fun uploadPins(pins: List<BenchPin>) {
            if (pins.isEmpty()) {
                vertexCount = 0
                return
            }
            var sumX = 0.0
            var sumY = 0.0
            for (p in pins) {
                sumX += MercatorProjection.longitudeToX(p.lng)
                sumY += MercatorProjection.latitudeToY(p.lat)
            }
            originX = sumX / pins.size
            originY = sumY / pins.size

            // 6 floats/vertex * 6 vertices/pin
            val floatsPerPin = 36
            val buf: FloatBuffer = ByteBuffer
                .allocateDirect(pins.size * floatsPerPin * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()

            // Corners relative to bottom-center tip: x in [-0.5..0.5], y in [-1.0..0.0]
            val cX = floatArrayOf(-0.5f, 0.5f, -0.5f, 0.5f, 0.5f, -0.5f)
            val cY = floatArrayOf(-1.0f, -1.0f, 0.0f, -1.0f, 0.0f, 0.0f)
            val uO = floatArrayOf(0f, 1f, 0f, 1f, 1f, 0f)
            val vO = floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f)

            for (p in pins) {
                val rx = (MercatorProjection.longitudeToX(p.lng) - originX).toFloat()
                val ry = (MercatorProjection.latitudeToY(p.lat) - originY).toFloat()
                val col = p.status.coerceIn(0, 2)
                val u0 = col / 3f
                val uSpan = 1f / 3f
                for (k in 0..5) {
                    buf.put(rx)
                    buf.put(ry)
                    buf.put(cX[k])
                    buf.put(cY[k])
                    buf.put(u0 + uO[k] * uSpan)
                    buf.put(vO[k])
                }
            }
            buf.position(0)
            vertexCount = pins.size * 6
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, vertexCount * 24, buf, GLES20.GL_STATIC_DRAW)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        }

        override fun render(v: GLViewport) {
            frames++
            val now = System.nanoTime()
            val zoom = ln(v.pos.scale) / ln(2.0)
            if (now - lastFpsTime >= 500_000_000L) {
                lastFps = ((frames * 1_000_000_000L) / (now - lastFpsTime)).toInt()
                frames = 0
                lastFpsTime = now
                onFrame(zoom, lastFps)
            }
            if (vertexCount == 0 || program == 0) return

            // Organic Maps 3-step sizing: xs (<z8), s (z8..14), full (z14+)
            val scaleFactor = when {
                zoom < 8.0 -> 0.50f
                zoom < 14.0 -> 0.72f
                else -> 1.0f
            }
            val pinW = 26f * density * scaleFactor
            val pinH = 32f * density * scaleFactor

            val worldPx = (Tile.SIZE * v.pos.scale).toFloat()
            val camRelX = (v.pos.x - originX).toFloat()
            val camRelY = (v.pos.y - originY).toFloat()
            val rad = Math.toRadians(-v.pos.bearing.toDouble())

            GLES20.glUseProgram(program)
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glDisable(GLES20.GL_DEPTH_TEST)

            GLES20.glUniform2f(uCamRel, camRelX, camRelY)
            GLES20.glUniform1f(uWorldPx, worldPx)
            GLES20.glUniform2f(uRot, cos(rad).toFloat(), sin(rad).toFloat())
            GLES20.glUniform2f(uHalfScreen, v.getWidth() * 0.5f, v.getHeight() * 0.5f)
            GLES20.glUniform2f(uPinSize, pinW, pinH)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
            GLES20.glUniform1i(uTex, 0)

            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
            GLES20.glEnableVertexAttribArray(aRelPos)
            GLES20.glEnableVertexAttribArray(aCorner)
            GLES20.glEnableVertexAttribArray(aUv)
            GLES20.glVertexAttribPointer(aRelPos, 2, GLES20.GL_FLOAT, false, 24, 0)
            GLES20.glVertexAttribPointer(aCorner, 2, GLES20.GL_FLOAT, false, 24, 8)
            GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 24, 16)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, vertexCount)

            GLES20.glDisableVertexAttribArray(aRelPos)
            GLES20.glDisableVertexAttribArray(aCorner)
            GLES20.glDisableVertexAttribArray(aUv)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        }
    }
}

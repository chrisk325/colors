package app.colors.tuner.engine

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.Surface
import app.colors.tuner.data.Effects
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import kotlin.math.max

/**
 * Filters frames with one full-screen shader pass, plus two tiny passes when HDR is on.
 * Renders only when the screen content changes: a still picture costs nothing.
 *
 * @param correction output a layer to blend over the original instead of the finished picture.
 * @param extended render highlights above SDR white into an extended-range (scRGB) surface.
 */
class GpuPipeline(
    private val output: Surface,
    override val width: Int,
    override val height: Int,
    fpsCap: Int,
    private val correction: Boolean,
    private val extended: Boolean,
    private val listener: PipelineListener,
) : Pipeline {
    private val thread = HandlerThread("colors-gl", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)
    private val pacer = Pacer(fpsCap)
    private val stats = Stats(listener)
    private val drawTask = Runnable(::draw)

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    private var texture: SurfaceTexture? = null
    private var inputSurface: Surface? = null
    private var sourceTex = 0
    private var half: Target? = null
    private var base: Target? = null
    private var main: Program? = null
    private var down: Program? = null
    private var blur: Program? = null
    private var probe: Program? = null
    private val texMatrix = FloatArray(16)
    private val identity = FloatArray(16).also { Matrix.setIdentityM(it, 0) }

    private var kernel = Kernel.of(Effects.NEUTRAL)
    private var peak = 1f
    private var marker = Marker.None
    private var hasFrame = false
    private var failures = 0

    override val input: Surface get() = inputSurface!!

    init {
        try {
            onGl { setup() }
        } catch (e: Exception) {
            runCatching { onGl { teardown() } }
            thread.quitSafely()
            throw IllegalStateException("This GPU could not be set up: ${e.cause?.message ?: e.message}", e)
        }
    }

    override fun setKernel(kernel: Kernel) {
        handler.post {
            this.kernel = kernel
            redraw()
        }
    }

    /** Gamma-encoded brightness of full highlights relative to SDR white. */
    fun setPeak(value: Float) {
        handler.post {
            if (peak != value) {
                peak = value
                redraw()
            }
        }
    }

    override fun setMarker(marker: Marker) {
        handler.post {
            this.marker = marker
            if (window == EGL14.EGL_NO_SURFACE) return@post
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glClearColor(0f, 0f, 0f, 0f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            if (marker != Marker.None) {
                GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
                GLES20.glScissor(0, height - markerY(height) - Marker.SIZE, Marker.SIZE, Marker.SIZE)
                GLES20.glClearColor(marker.r / 255f, marker.g / 255f, marker.b / 255f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
            }
            EGL14.eglSwapBuffers(display, window)
        }
    }

    override fun release() {
        handler.removeCallbacksAndMessages(null)
        runCatching { onGl { teardown() } }
        thread.quitSafely()
    }

    private fun <T> onGl(block: () -> T): T {
        val task = FutureTask(Callable { block() })
        handler.post(task)
        return task.get()
    }

    private fun setup() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "EGL init failed" }

        val config = chooseConfig(if (extended) 16 else 8)
        context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )
        check(context != EGL14.EGL_NO_CONTEXT) { "no OpenGL ES 2 context" }
        val attribs = if (extended) {
            intArrayOf(EGL_GL_COLORSPACE_KHR, EGL_GL_COLORSPACE_SCRGB_EXT, EGL14.EGL_NONE)
        } else {
            intArrayOf(EGL14.EGL_NONE)
        }
        window = EGL14.eglCreateWindowSurface(display, config, output, attribs, 0)
        check(window != EGL14.EGL_NO_SURFACE) { "no window surface (0x${Integer.toHexString(EGL14.eglGetError())})" }
        check(EGL14.eglMakeCurrent(display, window, window, context)) { "eglMakeCurrent failed" }

        GLES20.glDisable(GLES20.GL_DITHER)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        val quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
        quad.put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).position(0)
        val vbo = IntArray(1)
        GLES20.glGenBuffers(1, vbo, 0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo[0])
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, 32, quad, GLES20.GL_STATIC_DRAW)
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, 0)

        sourceTex = newTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        texture = SurfaceTexture(sourceTex).apply {
            setDefaultBufferSize(width, height)
            setOnFrameAvailableListener({ onFrame() }, handler)
        }
        inputSurface = Surface(texture)
        main = mainProgram(kernel)
        check(GLES20.glGetError() == GLES20.GL_NO_ERROR) { "GL error during setup" }
    }

    private fun chooseConfig(bits: Int): EGLConfig {
        val attribs = mutableListOf(
            EGL14.EGL_RED_SIZE, bits, EGL14.EGL_GREEN_SIZE, bits, EGL14.EGL_BLUE_SIZE, bits, EGL14.EGL_ALPHA_SIZE, bits,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
        )
        if (bits == 16) attribs += listOf(EGL_COLOR_COMPONENT_TYPE_EXT, EGL_COLOR_COMPONENT_TYPE_FLOAT_EXT)
        attribs += EGL14.EGL_NONE
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        EGL14.eglChooseConfig(display, attribs.toIntArray(), 0, configs, 0, 1, count, 0)
        return configs[0]?.takeIf { count[0] > 0 } ?: error("no $bits-bit EGL config")
    }

    private fun onFrame() {
        val st = texture ?: return
        // Always consume, so the compositor is never held up by our frame cap.
        runCatching { st.updateTexImage() }.onFailure { return }
        st.getTransformMatrix(texMatrix)
        hasFrame = true
        if (marker != Marker.None) probe() else schedule()
    }

    private fun redraw() {
        if (hasFrame && marker == Marker.None) schedule()
    }

    private fun schedule() {
        val wait = pacer.delayMs(System.nanoTime())
        handler.removeCallbacks(drawTask)
        if (wait == 0L) draw() else handler.postDelayed(drawTask, wait)
    }

    private fun draw() {
        if (window == EGL14.EGL_NO_SURFACE) return
        val start = System.nanoTime()
        pacer.drawn(start)
        val k = kernel
        val program = main?.takeIf { it.key == key(k) } ?: mainProgram(k).also {
            main?.delete()
            main = it
        }
        if (k.hdr > 0f) drawBase()

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, width, height)
        program.use()
        GLES20.glUniformMatrix4fv(program["uTex"], 1, false, texMatrix, 0)
        GLES20.glUniform2f(program["uTexel"], 1f / width, 1f / height)
        // GLES 2 needs column-major matrices, the kernel is row-major.
        val m = k.matrix
        val columns = floatArrayOf(m[0], m[3], m[6], m[1], m[4], m[7], m[2], m[5], m[8])
        GLES20.glUniformMatrix3fv(program["uColor"], 1, false, columns, 0)
        GLES20.glUniform1f(program["uOffset"], k.offset)
        if (k.sharpen > 0f) GLES20.glUniform1f(program["uSharpen"], k.sharpen)
        if (extended) GLES20.glUniform1f(program["uPeak"], peak)
        if (k.hdr > 0f) {
            GLES20.glUniform1f(program["uHdr"], k.hdr)
            GLES20.glUniform1i(program["uBase"], 1)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, base!!.texture)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        }
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        if (EGL14.eglSwapBuffers(display, window)) {
            failures = 0
            stats.frame(start, System.nanoTime())
        } else if (++failures == 10) {
            listener.onError("The GPU filter lost its overlay")
        }
    }

    /** Blurred luma, the reference the HDR effect measures local contrast against. */
    private fun drawBase() {
        val h = half ?: Target(max(1, width / 8), max(1, height / 8)).also { half = it }
        val b = base ?: Target(max(1, width / 16), max(1, height / 16)).also { base = it }
        val d = down ?: Program(Shaders.VERTEX, Shaders.DOWNSAMPLE, listOf("SHARPEN")).also { down = it }
        val g = blur ?: Program(Shaders.VERTEX, Shaders.BLUR, listOf("SHARPEN")).also { blur = it }

        h.bind()
        d.use()
        GLES20.glUniformMatrix4fv(d["uTex"], 1, false, texMatrix, 0)
        GLES20.glUniform2f(d["uTexel"], 2.5f / width, 2.5f / height)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        b.bind()
        g.use()
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, h.texture)
        GLES20.glUniformMatrix4fv(g["uTex"], 1, false, identity, 0)
        GLES20.glUniform2f(g["uTexel"], 2f / h.width, 2f / h.height)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun probe() {
        val target = half ?: Target(max(1, width / 8), max(1, height / 8)).also { half = it }
        val p = probe ?: Program(Shaders.VERTEX, Shaders.PROBE, emptyList()).also { probe = it }
        target.bind()
        p.use()
        GLES20.glUniformMatrix4fv(p["uTexF"], 1, false, texMatrix, 0)
        val x = Marker.SIZE / 2f / width
        val y = 1f - (markerY(height) + Marker.SIZE / 2f) / height
        GLES20.glUniform2f(p["uAt"], x, y)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        val px = ByteBuffer.allocateDirect(4)
        GLES20.glReadPixels(0, 0, 1, 1, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, px)
        listener.onProbe(px[0].toInt() and 255, px[1].toInt() and 255, px[2].toInt() and 255)
    }

    private fun key(k: Kernel) = buildList {
        if (k.sharpen > 0f) add("SHARPEN")
        if (k.hdr > 0f) add("HDR")
        // Highlights brighter than white cannot be expressed as a blend, so HDR output redraws.
        if (extended) add("EXTENDED") else if (correction) add("CORRECT")
    }

    private fun mainProgram(k: Kernel) = Program(Shaders.VERTEX, Shaders.MAIN, key(k))

    private fun teardown() {
        texture?.setOnFrameAvailableListener(null)
        inputSurface?.release()
        texture?.release()
        texture = null
        hasFrame = false
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
            EGL14.eglReleaseThread()
            // The display is shared with HWUI in this process, so it is never terminated here.
        }
        window = EGL14.EGL_NO_SURFACE
        context = EGL14.EGL_NO_CONTEXT
    }

    private class Target(val width: Int, val height: Int) {
        val texture = newTexture(GLES20.GL_TEXTURE_2D)
        private val framebuffer = IntArray(1)

        init {
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null,
            )
            GLES20.glGenFramebuffers(1, framebuffer, 0)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffer[0])
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, texture, 0,
            )
        }

        fun bind() {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffer[0])
            GLES20.glViewport(0, 0, width, height)
        }
    }

    private class Program(vertex: String, fragment: String, val key: List<String>) {
        private val id = GLES20.glCreateProgram()
        private val locations = HashMap<String, Int>()

        init {
            val defines = key.joinToString("") { "#define $it\n" }
            val v = compile(GLES20.GL_VERTEX_SHADER, defines + vertex)
            // #extension must come before any other token, so defines go right after that line.
            val f = compile(GLES20.GL_FRAGMENT_SHADER, withDefines(fragment.trimStart(), defines))
            GLES20.glAttachShader(id, v)
            GLES20.glAttachShader(id, f)
            GLES20.glBindAttribLocation(id, 0, "aPos")
            GLES20.glLinkProgram(id)
            GLES20.glDeleteShader(v)
            GLES20.glDeleteShader(f)
            val ok = IntArray(1)
            GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, ok, 0)
            check(ok[0] != 0) { "shader link: ${GLES20.glGetProgramInfoLog(id)}" }
        }

        operator fun get(name: String) = locations.getOrPut(name) { GLES20.glGetUniformLocation(id, name) }

        fun use() = GLES20.glUseProgram(id)

        fun delete() = GLES20.glDeleteProgram(id)

        private fun withDefines(source: String, defines: String): String {
            if (!source.startsWith("#extension")) return defines + source
            val end = source.indexOf('\n') + 1
            return source.substring(0, end) + defines + source.substring(end)
        }

        private fun compile(type: Int, source: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, source)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "shader: ${GLES20.glGetShaderInfoLog(s)}" }
            return s
        }
    }

    private companion object {
        const val EGL_COLOR_COMPONENT_TYPE_EXT = 0x3339
        const val EGL_COLOR_COMPONENT_TYPE_FLOAT_EXT = 0x333B
        const val EGL_GL_COLORSPACE_KHR = 0x309D
        const val EGL_GL_COLORSPACE_SCRGB_EXT = 0x3351

        fun newTexture(target: Int): Int {
            val t = IntArray(1)
            GLES20.glGenTextures(1, t, 0)
            GLES20.glBindTexture(target, t[0])
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            return t[0]
        }
    }
}

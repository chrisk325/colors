package app.colors.tuner.engine

import android.content.Context
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.Surface
import android.view.SurfaceControl
import java.util.function.Consumer
import kotlin.math.pow

data class LiveOptions(
    val cpu: Boolean,
    val correction: Boolean,
    val buffer: Point,
    val fpsCap: Int,
    val extended: Boolean,
    val hideFromCapture: Boolean,
    val windowAlpha: Float,
)

/**
 * Mirrors the screen into a [Pipeline] and shows the result on a [CaptureProofOverlay].
 * Main thread only. One virtual display lives as long as the projection, because Android 14+
 * allows only one per consent; everything else is rebuilt on rotation or option changes.
 */
class LiveFilter(
    context: Context,
    private val projection: MediaProjection,
    private val events: Events,
) {
    interface Events {
        fun onRunning(options: LiveOptions)
        fun onStats(fps: Float, frameMs: Float)
        fun onFailed(message: String, options: LiveOptions)
    }

    private val main = Handler(Looper.getMainLooper())
    private val display: Display = (context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
        .getDisplay(Display.DEFAULT_DISPLAY)
    private val density = context.resources.configuration.densityDpi

    private var virtualDisplay: VirtualDisplay? = null
    private var overlay: CaptureProofOverlay? = null
    private var pipeline: Pipeline? = null
    private var options: LiveOptions? = null
    private var screen: Point? = null
    private var kernel: Kernel? = null
    private var ratioListener: Consumer<Display>? = null

    // Result of the loop self-test. It only depends on how we capture, so once is enough.
    private var verified: Boolean? = null
    private var generation = 0

    val isActive get() = options != null

    /** Starts, or restarts if something relevant changed. Cheap when nothing did. */
    fun show(host: OverlayHost, options: LiveOptions, kernel: Kernel) {
        this.kernel = kernel
        val size = realSize(display)
        if (this.options == options && screen == size && overlay != null) {
            pipeline?.let { if (testing == Marker.None) it.setKernel(kernel) }
            return
        }
        hide()
        if (verified != null && this.lastHide != options.hideFromCapture) verified = null
        lastHide = options.hideFromCapture
        this.options = options
        screen = size
        val gen = ++generation
        overlay = try {
            CaptureProofOverlay(
                host, size, options.buffer, options.windowAlpha, options.hideFromCapture, options.extended,
                onReady = { surface, sc -> if (gen == generation) attach(surface, sc, options, gen) },
                onLost = {
                    if (gen == generation) {
                        val wasRunning = pipeline != null
                        detach()
                        if (!wasRunning) fail("This device does not let the overlay stay out of screen capture.", options)
                    }
                },
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "overlay rejected", e)
            fail("The system refused the overlay window. Check the overlay permission.", options)
            null
        }
    }

    /** Removes the overlay and stops all work, but keeps the capture session for later. */
    fun hide() {
        generation++
        detach()
        overlay?.release()
        overlay = null
        options = null
        screen = null
    }

    fun release() {
        hide()
        virtualDisplay?.release()
        virtualDisplay = null
    }

    private var lastHide = true
    private var testing = Marker.None

    private fun attach(surface: Surface, sc: SurfaceControl?, options: LiveOptions, gen: Int) {
        val listener = object : PipelineListener {
            override fun onProbe(r: Int, g: Int, b: Int) {
                main.post { if (gen == generation) onProbed(r, g, b, gen, options) }
            }

            override fun onStats(fps: Float, frameMs: Float) {
                main.post { if (gen == generation) events.onStats(fps, frameMs) }
            }

            override fun onError(message: String) {
                main.post { if (gen == generation) fail(message, options) }
            }
        }
        val p = try {
            if (options.cpu) {
                CpuPipeline(surface, options.buffer.x, options.buffer.y, options.fpsCap, options.correction, listener)
            } else {
                GpuPipeline(
                    surface, options.buffer.x, options.buffer.y, options.fpsCap, options.correction, options.extended, listener,
                )
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "pipeline failed", e)
            fail(e.message ?: "The filter could not start.", options)
            return
        }
        pipeline = p
        if (options.extended && sc != null && p is GpuPipeline) startHdr(p, sc)

        if (verified == true) go(p, options) else beginTest(p, options, gen)
        try {
            capture(p)
        } catch (e: RuntimeException) {
            Log.w(TAG, "virtual display failed", e)
            fail("Screen capture could not start. Switch the filter on again.", options)
        }
    }

    private fun capture(p: Pipeline) {
        val vd = virtualDisplay
        if (vd == null) {
            virtualDisplay = projection.createVirtualDisplay(
                "Colors", p.width, p.height, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, p.input, null, main,
            )
        } else {
            vd.resize(p.width, p.height, density)
            vd.surface = p.input
        }
    }

    /**
     * Before the first filtered frame, paint a small square and look for it in the capture. If it
     * shows up, this device captures our overlay and filtering would feed back into itself. A
     * second colour rules out that the screen just happened to be that colour.
     */
    private fun beginTest(p: Pipeline, options: LiveOptions, gen: Int) {
        testing = Marker.Magenta
        p.setMarker(testing)
        main.postDelayed({ if (gen == generation && testing != Marker.None) passTest(p, options) }, SELF_TEST_MS)
    }

    private fun onProbed(r: Int, g: Int, b: Int, gen: Int, options: LiveOptions) {
        val p = pipeline ?: return
        if (!testing.matches(r, g, b)) return
        if (testing == Marker.Magenta) {
            testing = Marker.Green
            p.setMarker(testing)
            return
        }
        testing = Marker.None
        verified = false
        fail(
            if (options.hideFromCapture) {
                "This device records the overlay itself, so the live filter cannot run on the whole screen. " +
                    "Try Engine > Capture > Single app, or the light overlay."
            } else {
                "The whole screen was shared. Start again and choose a single app."
            },
            options,
        )
    }

    private fun passTest(p: Pipeline, options: LiveOptions) {
        testing = Marker.None
        verified = true
        go(p, options)
    }

    private fun go(p: Pipeline, options: LiveOptions) {
        testing = Marker.None
        p.setMarker(Marker.None)
        kernel?.let(p::setKernel)
        events.onRunning(options)
    }

    private fun startHdr(p: GpuPipeline, sc: SurfaceControl) {
        if (Build.VERSION.SDK_INT < 34) return
        val apply = Consumer<Display> { d ->
            val ratio = d.hdrSdrRatio.coerceIn(1f, MAX_HDR_RATIO)
            // The surface is gamma-encoded, so the linear headroom has to be encoded as well.
            p.setPeak(ratio.pow(1f / 2.2f))
            if (sc.isValid) {
                SurfaceControl.Transaction().use { it.setExtendedRangeBrightness(sc, ratio, MAX_HDR_RATIO).apply() }
            }
        }
        apply.accept(display)
        if (display.isHdrSdrRatioAvailable) {
            display.registerHdrSdrRatioChangedListener({ main.post(it) }, apply)
            ratioListener = apply
        }
    }

    /** Deferred, because this is often reached from inside a callback of the very view it removes. */
    private fun fail(message: String, options: LiveOptions) {
        val gen = generation
        main.post {
            if (gen != generation) return@post
            hide()
            events.onFailed(message, options)
        }
    }

    private fun detach() {
        testing = Marker.None
        if (Build.VERSION.SDK_INT >= 34) ratioListener?.let(display::unregisterHdrSdrRatioChangedListener)
        ratioListener = null
        // Stop the producer before its surface goes away.
        virtualDisplay?.surface = null
        pipeline?.release()
        pipeline = null
    }

    private companion object {
        const val TAG = "Colors"
        const val SELF_TEST_MS = 500L
        const val MAX_HDR_RATIO = 4f
    }
}

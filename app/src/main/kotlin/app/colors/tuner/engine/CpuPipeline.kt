package app.colors.tuner.engine

import android.graphics.PixelFormat
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.Surface
import app.colors.tuner.data.Effects
import java.util.concurrent.CountDownLatch

/** Filters frames with the native SIMD kernel. Our own process never touches the GPU. */
class CpuPipeline(
    output: Surface,
    override val width: Int,
    override val height: Int,
    fpsCap: Int,
    private val listener: PipelineListener,
) : Pipeline {
    private val thread = HandlerThread("colors-cpu", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)
    private val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
    private val pacer = Pacer(fpsCap)
    private val stats = Stats(listener)
    private val drawTask = Runnable(::draw)

    // Leave a core for the app being filtered.
    private val threads = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 4)
    private var native = NativeFilter.open(output, width, height, threads)
    private var params = Kernel.of(Effects.NEUTRAL).toArray()
    private var marker = Marker.None
    private var failures = 0

    /** Last frame, kept so that a slider move is visible on a still screen. */
    private var held: Image? = null

    override val input: Surface get() = reader.surface

    init {
        if (native == 0L) {
            reader.close()
            thread.quitSafely()
            error("Could not open the overlay for CPU drawing")
        }
        reader.setOnImageAvailableListener({ schedule() }, handler)
    }

    override fun setKernel(kernel: Kernel) {
        handler.post {
            params = kernel.toArray()
            if (held != null && marker == Marker.None) schedule()
        }
    }

    override fun setMarker(marker: Marker) {
        handler.post {
            this.marker = marker
            if (native == 0L) return@post
            val rgba = (0xFF shl 24) or (marker.b shl 16) or (marker.g shl 8) or marker.r
            NativeFilter.mark(native, 0, markerY(height), if (marker == Marker.None) 0 else Marker.SIZE, rgba)
        }
    }

    private fun schedule() {
        val wait = pacer.delayMs(System.nanoTime())
        handler.removeCallbacks(drawTask)
        if (wait == 0L) draw() else handler.postDelayed(drawTask, wait)
    }

    private fun draw() {
        if (native == 0L) return
        val start = System.nanoTime()
        runCatching { reader.acquireLatestImage() }.getOrNull()?.let {
            held?.close()
            held = it
        }
        val plane = held?.planes?.get(0) ?: return
        if (marker != Marker.None) {
            val at = (markerY(height) + Marker.SIZE / 2) * plane.rowStride + Marker.SIZE / 2 * plane.pixelStride
            val b = plane.buffer
            listener.onProbe(b.get(at).toInt() and 255, b.get(at + 1).toInt() and 255, b.get(at + 2).toInt() and 255)
            return
        }
        pacer.drawn(start)
        if (NativeFilter.render(native, plane.buffer, plane.rowStride, params)) {
            failures = 0
            stats.frame(start, System.nanoTime())
        } else if (++failures == 10) {
            listener.onError("CPU filter could not draw to the overlay")
        }
    }

    override fun release() {
        val done = CountDownLatch(1)
        handler.removeCallbacksAndMessages(null)
        handler.post {
            reader.setOnImageAvailableListener(null, null)
            held?.close()
            held = null
            NativeFilter.close(native)
            native = 0L
            reader.close()
            done.countDown()
        }
        done.await()
        thread.quitSafely()
    }
}

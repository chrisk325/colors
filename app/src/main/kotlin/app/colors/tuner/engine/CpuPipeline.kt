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

/**
 * Filters frames with the native SIMD kernel. Our own process never touches the GPU. Areas that did
 * not change, such as letterbox bars, a paused film or a still menu, are not processed again.
 */
class CpuPipeline(
    output: Surface,
    override val width: Int,
    override val height: Int,
    fpsCap: Int,
    private val correction: Boolean,
    private val listener: PipelineListener,
) : Pipeline {
    private val thread = HandlerThread("colors-cpu", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)
    private val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
    private val pacer = Pacer(fpsCap)
    private val stats = Stats(listener)
    private val drawTask = Runnable(::draw)

    // At most half the cores: the rest belong to the video player being filtered.
    private val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 3)
    private var native = NativeFilter.open(output, width, height, threads)
    private var params = Kernel.of(Effects.NEUTRAL).toArray(correction)
    private var marker = Marker.None
    private var failures = 0

    /** Last frame, kept so that a slider move is visible on a still screen. */
    private var held: Image? = null
    private var redrawAll = true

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
            params = kernel.toArray(correction)
            redrawAll = true
            if (held != null && marker == Marker.None) schedule()
        }
    }

    override fun setMarker(marker: Marker) {
        handler.post {
            this.marker = marker
            redrawAll = true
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
        val before = held
        val fresh = runCatching { reader.acquireLatestImage() }.getOrNull()
        val image = fresh ?: before ?: return
        held = image
        try {
            val plane = image.planes[0]
            if (marker != Marker.None) {
                val at = (markerY(height) + Marker.SIZE / 2) * plane.rowStride + Marker.SIZE / 2 * plane.pixelStride
                val b = plane.buffer
                listener.onProbe(b.get(at).toInt() and 255, b.get(at + 1).toInt() and 255, b.get(at + 2).toInt() and 255)
                return
            }
            if (fresh == null && !redrawAll) return
            val old = if (redrawAll) null else before?.planes?.get(0)
            val result = NativeFilter.render(
                native, plane.buffer, plane.rowStride, old?.buffer, old?.rowStride ?: 0, params,
            )
            redrawAll = result < 0
            if (result > 0) {
                failures = 0
                pacer.drawn(start)
                stats.frame(start, System.nanoTime())
            } else if (result < 0 && ++failures == 10) {
                listener.onError("CPU filter could not draw to the overlay")
            }
        } finally {
            if (fresh != null) before?.close()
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

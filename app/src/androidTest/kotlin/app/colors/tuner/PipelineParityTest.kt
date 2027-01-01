package app.colors.tuner

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.colors.tuner.data.Effects
import app.colors.tuner.engine.CpuPipeline
import app.colors.tuner.engine.GpuPipeline
import app.colors.tuner.engine.Kernel
import app.colors.tuner.engine.Pipeline
import app.colors.tuner.engine.PipelineListener
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Feeds one picture through the real GPU and CPU pipelines and compares what comes out. */
@RunWith(AndroidJUnit4::class)
class PipelineParityTest {
    private val w = 320
    private val h = 192

    private val picture = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
        for (y in 0 until h) for (x in 0 until w) {
            val edge = if ((x / 40 + y / 32) % 2 == 0) 40 else 0
            setPixel(x, y, (255 shl 24) or ((x * 200 / w + edge) shl 16) or ((y * 200 / h + 10) shl 8) or (200 - x * 180 / w))
        }
        // Stands in for a DRM-protected video.
        for (y in 64 until 96) for (x in 200 until 260) setPixel(x, y, 0xFF000000.toInt())
    }

    private val silent = object : PipelineListener {
        override fun onProbe(r: Int, g: Int, b: Int) = Unit
        override fun onStats(fps: Float, frameMs: Float) = Unit
        override fun onError(message: String) = throw AssertionError(message)
    }

    private fun run(effects: Effects, make: (ImageReader) -> Pipeline): IntArray {
        val thread = HandlerThread("out").apply { start() }
        val out = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        val frames = LinkedBlockingQueue<IntArray>()
        out.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.use { frames.add(pixels(it)) } }, Handler(thread.looper))
        val p = make(out)
        try {
            p.setKernel(Kernel.of(effects))
            val canvas = p.input.lockCanvas(Rect(0, 0, w, h))
            canvas.drawBitmap(picture, 0f, 0f, null)
            p.input.unlockCanvasAndPost(canvas)
            var last = frames.poll(40, TimeUnit.SECONDS) ?: error("no frame")
            while (true) last = frames.poll(700, TimeUnit.MILLISECONDS) ?: break
            return last
        } finally {
            p.release()
            out.close()
            thread.quitSafely()
        }
    }

    private fun pixels(image: Image): IntArray {
        val plane = image.planes[0]
        return IntArray(w * h * 4) { i ->
            val x = i / 4 % w
            val y = i / 4 / w
            plane.buffer.get(y * plane.rowStride + x * 4 + i % 4).toInt() and 255
        }
    }

    private fun gpu(e: Effects, correction: Boolean = false) =
        run(e) { GpuPipeline(it.surface, w, h, 0, correction, false, silent) }

    private fun cpu(e: Effects, correction: Boolean = false) = run(e) { CpuPipeline(it.surface, w, h, 0, correction, silent) }

    private fun compare(e: Effects, average: Double) {
        val a = gpu(e)
        val b = cpu(e)
        val mean = a.indices.sumOf { abs(a[it] - b[it]) }.toDouble() / a.size
        assertTrue("$e: GPU and CPU differ by $mean on average", mean <= average)
    }

    @Test fun neutralLeavesThePictureAlone() {
        for (out in listOf(gpu(Effects.NEUTRAL), cpu(Effects.NEUTRAL))) {
            for (i in 0 until w * h) {
                val c = picture.getPixel(i % w, i / w)
                assertEquals((c shr 16 and 255).toFloat(), out[i * 4].toFloat(), 2f)
                assertEquals((c and 255).toFloat(), out[i * 4 + 2].toFloat(), 2f)
            }
        }
    }

    @Test fun matrixEffectsMatch() = compare(Effects(contrast = 30, saturation = 40, brightness = 15), 1.0)

    @Test fun sharpnessMatches() = compare(Effects(sharpness = 80), 1.0)

    @Test fun hdrMatches() = compare(Effects(hdr = 100), 3.0)

    @Test fun everythingAtOnceMatches() = compare(Effects(60, 20, 30, 5, 50), 4.0)

    @Test fun correctionBlendedOverTheOriginalEqualsTheFilteredPicture() {
        val e = Effects(hdr = 30, contrast = 20, saturation = 30, sharpness = 20)
        for (make in listOf<(Boolean) -> IntArray>({ gpu(e, it) }, { cpu(e, it) })) {
            val finished = make(false)
            val layer = make(true)
            var error = 0L
            for (i in 0 until w * h) {
                val c = picture.getPixel(i % w, i / w)
                val original = intArrayOf(c shr 16 and 255, c shr 8 and 255, c and 255)
                for (ch in 0..2) {
                    val blended = layer[i * 4 + ch] + original[ch] * (255 - layer[i * 4 + 3]) / 255f
                    error += abs(blended - finished[i * 4 + ch]).toLong()
                }
            }
            assertTrue("average error ${error / (w * h * 3f)}", error / (w * h * 3f) < 1f)
        }
    }

    @Test fun protectedVideoBecomesAHole() {
        val e = Effects(hdr = 80, contrast = -50, brightness = 60, sharpness = 60)
        for (out in listOf(gpu(e), cpu(e))) {
            val inside = (80 * w + 230) * 4
            assertEquals(listOf(0, 0, 0, 0), out.slice(inside until inside + 4))
            val outside = (20 * w + 100) * 4
            assertEquals(255, out[outside + 3])
        }
    }
}

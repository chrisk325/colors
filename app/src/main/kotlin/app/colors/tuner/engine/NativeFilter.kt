package app.colors.tuner.engine

import android.graphics.Bitmap
import android.view.Surface
import java.nio.ByteBuffer

/** JNI surface of the CPU filter, see src/main/cpp. Handles are not thread-safe. */
object NativeFilter {
    init {
        System.loadLibrary("colorsfilter")
    }

    /** @return 0 on failure. */
    @JvmStatic external fun open(surface: Surface, width: Int, height: Int, threads: Int): Long

    @JvmStatic external fun close(handle: Long)

    /**
     * @param previous the frame before, or null to redraw everything.
     * @return 1 drawn, 0 nothing had changed, -1 failed.
     */
    @JvmStatic external fun render(
        handle: Long,
        current: ByteBuffer,
        stride: Int,
        previous: ByteBuffer?,
        previousStride: Int,
        params: FloatArray,
    ): Int

    @JvmStatic external fun mark(handle: Long, x: Int, y: Int, size: Int, rgba: Int): Boolean

    @JvmStatic external fun bitmap(src: Bitmap, dst: Bitmap, params: FloatArray): Boolean
}

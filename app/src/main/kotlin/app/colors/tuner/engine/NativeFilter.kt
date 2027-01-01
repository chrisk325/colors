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

    @JvmStatic external fun render(handle: Long, src: ByteBuffer, stride: Int, params: FloatArray): Boolean

    @JvmStatic external fun mark(handle: Long, x: Int, y: Int, size: Int, rgba: Int): Boolean

    @JvmStatic external fun bitmap(src: Bitmap, dst: Bitmap, params: FloatArray): Boolean
}

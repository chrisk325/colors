package app.colors.tuner.engine

import app.colors.tuner.data.Effects

/**
 * Effect values compiled to what the filters consume. The same numbers drive the GLSL shader, the
 * native CPU kernel, the SurfaceFlinger matrix and the plain overlay, so all four look alike.
 */
data class Kernel(
    /** Row-major 3x3 matrix applied to gamma-encoded RGB. */
    val matrix: List<Float>,
    /** Added to every channel after the matrix. */
    val offset: Float,
    val sharpen: Float,
    val hdr: Float,
) {
    /**
     * Layout of `colors::Params` in filter.h.
     *
     * @param correction output a layer to blend over the original instead of the finished picture.
     */
    fun toArray(correction: Boolean) = FloatArray(13).also { a ->
        matrix.forEachIndexed { i, v -> a[i] = v }
        a[9] = offset
        a[10] = sharpen
        a[11] = hdr
        a[12] = if (correction) 1f else 0f
    }

    companion object {
        private const val WR = 0.2126f
        private const val WG = 0.7152f
        private const val WB = 0.0722f

        fun of(e: Effects): Kernel {
            val (matrix, offset) = compile(contrast(e), saturation(e), brightness(e))
            return Kernel(matrix, offset, sharpen = e.sharpness / 100f * 1.6f, hdr = e.hdr / 100f)
        }

        /**
         * Matrix-only approximation for the root path: HDR becomes a little extra contrast and
         * colour, sharpness is impossible because a matrix only sees one pixel at a time.
         */
        fun matrixOnly(e: Effects): Kernel {
            val h = e.hdr / 100f
            val (matrix, offset) = compile(
                contrast(e) * (1f + 0.20f * h),
                saturation(e) * (1f + 0.25f * h),
                brightness(e) * (1f + 0.05f * h),
            )
            return Kernel(matrix, offset, sharpen = 0f, hdr = 0f)
        }

        internal fun contrast(e: Effects) = (e.contrast / 100f).let { 1f + it * if (it >= 0) 0.8f else 0.6f }
        internal fun saturation(e: Effects) = 1f + e.saturation / 100f
        internal fun brightness(e: Effects) = (e.brightness / 100f).let { 1f + it * if (it >= 0) 0.6f else 0.7f }

        private fun compile(contrast: Float, saturation: Float, gain: Float): Pair<List<Float>, Float> {
            val k = contrast * gain
            val w = floatArrayOf(WR, WG, WB)
            val m = List(9) { i ->
                val row = i / 3
                val col = i % 3
                k * ((1f - saturation) * w[col] + if (row == col) saturation else 0f)
            }
            return m to 0.5f - 0.5f * contrast
        }
    }
}

/** SurfaceFlinger transaction 1015 wants a column-major mat4 whose last column is the translation. */
fun Kernel.toColumnMajor4x4(): FloatArray = FloatArray(16).also { o ->
    for (row in 0..2) {
        for (col in 0..2) o[col * 4 + row] = matrix[row * 3 + col]
        o[12 + row] = offset
    }
    o[15] = 1f
}

/**
 * What a plain translucent window can do: `screen = color * alpha + screen * (1 - alpha)`.
 * It can only reduce brightness and contrast, never boost them.
 */
data class Tint(val alpha: Float, val gray: Float) {
    companion object {
        /** @param maxAlpha most opaque the window may be. */
        fun of(e: Effects, maxAlpha: Float = 0.95f): Tint {
            val contrast = Kernel.contrast(e).coerceAtMost(1f)
            val gain = Kernel.brightness(e).coerceAtMost(1f)
            val keep = (contrast * gain).coerceIn(1f - maxAlpha, 1f)
            val alpha = 1f - keep
            val lift = (0.5f - 0.5f * contrast).coerceIn(0f, alpha)
            return Tint(alpha, if (alpha > 0f) lift / alpha else 0f)
        }

        /** True when the overlay reproduces these effects exactly, so nothing heavier is needed. */
        fun canShow(e: Effects) =
            e.hdr == 0 && e.sharpness == 0 && e.saturation == 0 && e.contrast <= 0 && e.brightness <= 0
    }
}

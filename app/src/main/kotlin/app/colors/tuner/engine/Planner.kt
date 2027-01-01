package app.colors.tuner.engine

import app.colors.tuner.data.Effects
import app.colors.tuner.data.Layer
import app.colors.tuner.data.Method
import app.colors.tuner.data.Quality

/** What the device can do, gathered once at start. */
data class Capabilities(
    val sdk: Int,
    val lowRam: Boolean,
    val rooted: Boolean,
) {
    /** SurfaceControl, which keeps the overlay out of its own capture, arrived in Android 9. */
    val canLive get() = sdk >= 28
}

enum class Renderer { None, Tint, Root, Live }

/** Pure decisions, separated from Android so that they can be unit-tested. */
object Planner {
    /** Always the cheapest renderer that can show [effects]. */
    fun renderer(method: Method, effects: Effects, caps: Capabilities): Renderer {
        if (effects.isNeutral) return Renderer.None
        return when (method) {
            Method.Root -> Renderer.Root
            Method.Tint -> Renderer.Tint
            Method.Live -> if (caps.canLive) Renderer.Live else Renderer.Tint
            Method.Auto -> when {
                // A matrix is exact for these three; HDR and sharpness need to see neighbouring pixels.
                caps.rooted && effects.hdr == 0 && effects.sharpness == 0 -> Renderer.Root
                Tint.canShow(effects) -> Renderer.Tint
                caps.canLive -> Renderer.Live
                caps.rooted -> Renderer.Root
                else -> Renderer.Tint
            }
        }
    }

    /** Whether to ask for screen capture when the filter is switched on. */
    fun wantsCapture(method: Method, caps: Capabilities): Boolean = when (method) {
        Method.Live -> caps.canLive
        Method.Auto -> caps.canLive && !caps.rooted
        Method.Root, Method.Tint -> false
    }

    /** Resolution of the filter, in pixels. Sides are even, and the aspect ratio is kept. */
    fun bufferSize(w: Int, h: Int, quality: Quality, cpu: Boolean, lowRam: Boolean, layer: Layer, autoStep: Int): Pair<Int, Int> {
        val scale = if (quality != Quality.Auto) {
            quality.scale
        } else {
            // A correction only carries colour, so it needs far fewer pixels than a replacement.
            val target = when (layer) {
                Layer.Correction -> if (cpu) (if (lowRam) 480 else 540) else (if (lowRam) 540 else 720)
                Layer.Redraw -> if (cpu) (if (lowRam) 540 else 720) else (if (lowRam) 720 else 1080)
            }
            val fit = (target.toFloat() / minOf(w, h)).coerceAtMost(1f)
            fit * AUTO_STEPS[autoStep.coerceIn(AUTO_STEPS.indices)]
        }
        fun even(v: Int) = (v * scale).toInt().coerceAtLeast(64) and 1.inv()
        return even(w) to even(h)
    }

    val AUTO_STEPS = floatArrayOf(1f, 0.75f, 0.5f)

    /**
     * Auto quality steps down when a frame takes longer than this on average. Half of a 30 fps
     * frame, so that the filter never competes with the video decoder for long.
     */
    const val SLOW_FRAME_MS = 16f

    fun fpsCap(chosen: Int, lowRam: Boolean): Int = if (chosen == 0 && lowRam) 30 else chosen
}

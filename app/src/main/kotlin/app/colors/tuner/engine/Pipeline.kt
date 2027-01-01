package app.colors.tuner.engine

import android.view.Surface
import kotlin.math.min

/** Captured frames in, filtered frames out. Implementations own a thread; all calls are safe from any thread. */
interface Pipeline {
    val width: Int
    val height: Int

    /** Hand this to the virtual display. */
    val input: Surface

    fun setKernel(kernel: Kernel)

    /** Paint a marker square (or nothing, for [Marker.None]) on an otherwise transparent overlay. */
    fun setMarker(marker: Marker)

    /** Blocks until the thread is gone. The output surface must still be alive. */
    fun release()
}

enum class Marker(val r: Int, val g: Int, val b: Int) {
    None(0, 0, 0),
    Magenta(255, 0, 255),
    Green(0, 255, 0);

    /** Tolerant: a window alpha of 0.8 and the capture's own scaling both dilute the colour. */
    fun matches(r: Int, g: Int, b: Int): Boolean = when (this) {
        None -> false
        Magenta -> min(r, b) > g + 90
        Green -> g > r + 90 && g > b + 90
    }

    companion object {
        const val SIZE = 24
    }
}

interface PipelineListener {
    /** Colour of the captured frame at the centre of the marker, only while a marker is set. */
    fun onProbe(r: Int, g: Int, b: Int)

    /** Called about once a second while frames are flowing. */
    fun onStats(fps: Float, frameMs: Float)

    fun onError(message: String)
}

/** Marker position: left edge, half way down, away from rounded corners and status icons. */
internal fun markerY(height: Int) = (height - Marker.SIZE) / 2

/** Shared frame pacing: cap the rate, but never lose the last frame of a burst. */
internal class Pacer(fpsCap: Int) {
    // Half a 60 Hz frame of slack, so that vsync jitter never makes us skip a frame we could show.
    private val minInterval = if (fpsCap > 0) 1_000_000_000L / fpsCap - 8_000_000L else 0L
    private var last = 0L

    /** @return 0 to draw now, otherwise milliseconds to wait. */
    fun delayMs(now: Long): Long {
        val wait = last + minInterval - now
        // The delay only matters for the last frame of a burst. It is longer than one screen
        // refresh, so that while things keep moving a fresh frame always gets in first.
        return if (minInterval == 0L || last == 0L || wait <= 0) 0 else wait / 1_000_000 + 20
    }

    fun drawn(now: Long) {
        last = now
    }
}

internal class Stats(private val listener: PipelineListener) {
    private var since = 0L
    private var frames = 0
    private var busy = 0L

    fun frame(start: Long, end: Long) {
        if (since == 0L || start - since > 3_000_000_000L) {
            since = start
            frames = 0
            busy = 0
        }
        frames++
        busy += end - start
        val elapsed = end - since
        if (elapsed >= 1_000_000_000L) {
            listener.onStats(frames * 1e9f / elapsed, busy / 1e6f / frames)
            since = end
            frames = 0
            busy = 0
        }
    }
}

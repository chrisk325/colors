package app.colors.tuner.engine

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.Process
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceControl
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import androidx.annotation.RequiresApi

/** Where overlay windows may be created from, best option first. */
data class OverlayHost(val context: Context, val windowType: Int, val trusted: Boolean) {
    /**
     * Since Android 12, touches are only passed through a normal app overlay when it is at most
     * 80% opaque. Accessibility overlays are trusted and exempt. With nothing but a remote control
     * the rule is irrelevant.
     */
    fun maxWindowAlpha(hasPointer: Boolean): Float =
        if (trusted || !hasPointer || Build.VERSION.SDK_INT < 31) 1f else 0.8f
}

@Suppress("DEPRECATION")
fun realSize(display: Display): Point = Point().also(display::getRealSize)

// Not hardware accelerated: these windows draw once at most, which is not worth the memory of a
// GPU context that would stay around for as long as the filter runs.
@Suppress("DEPRECATION")
private fun baseParams(host: OverlayHost, size: Point, windowAlpha: Float) = WindowManager.LayoutParams(
    size.x,
    size.y,
    host.windowType,
    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
    PixelFormat.TRANSLUCENT,
).apply {
    gravity = Gravity.TOP or Gravity.START
    alpha = windowAlpha
    title = "Colors"
    if (Build.VERSION.SDK_INT >= 30) {
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        fitInsetsTypes = 0
    } else if (Build.VERSION.SDK_INT >= 28) {
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }
}

/** Full-screen solid colour. Practically free: one blended layer and no redraws. */
class TintOverlay(private val host: OverlayHost, size: Point, windowAlpha: Float) {
    private val wm = host.context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val view = View(host.context)
    private val windowAlpha = windowAlpha

    init {
        wm.addView(view, baseParams(host, size, windowAlpha))
    }

    fun show(tint: Tint) {
        val a = (tint.alpha / windowAlpha).coerceAtMost(1f)
        val g = (tint.gray * 255).toInt()
        view.setBackgroundColor(Color.argb((a * 255).toInt(), g, g, g))
    }

    fun release() = runCatching { wm.removeViewImmediate(view) }
}

/**
 * Full-screen, touch-transparent window with a surface that SurfaceFlinger leaves out of screen
 * captures. The buffer may be smaller than the screen; the compositor scales it up.
 */
class CaptureProofOverlay(
    private val host: OverlayHost,
    private val screen: Point,
    private val buffer: Point,
    windowAlpha: Float,
    private val hideFromCapture: Boolean,
    private val halfFloat: Boolean,
    private val onReady: (Surface, SurfaceControl?) -> Unit,
    private val onLost: () -> Unit,
) : SurfaceHolder.Callback {
    private val wm = host.context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val view = SurfaceView(host.context)
    private var child: ChildLayer? = null
    private var ready = false

    init {
        // The surface stays below its (empty) window, the default. The system then knows that nothing
        // of the window is visible and leaves it out of composition; on top, it would cost the
        // display hardware one more full-screen layer. Small chips only have a few.
        val format = if (halfFloat) PixelFormat.RGBA_F16 else PixelFormat.RGBA_8888
        view.holder.setFormat(format)
        if (usesSurfaceView) view.holder.setFixedSize(buffer.x, buffer.y)
        view.holder.addCallback(this)
        wm.addView(view, baseParams(host, screen, windowAlpha))
    }

    /** Before Android 12 the flag can only be given at creation, so we need a layer of our own. */
    private val usesSurfaceView get() = !hideFromCapture || Build.VERSION.SDK_INT >= 31

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (ready) return
        if (usesSurfaceView) {
            if (width != buffer.x || height != buffer.y) return
            val sc = if (Build.VERSION.SDK_INT >= 29) view.surfaceControl else null
            if (hideFromCapture && (sc == null || !HiddenApi.skipScreenshot(sc))) {
                onLost()
                return
            }
            ready = true
            onReady(holder.surface, sc)
        } else {
            val layer = runCatching {
                if (Build.VERSION.SDK_INT >= 29) ChildLayer.onQ(view, screen, buffer) else ChildLayer.onPie(view, screen, buffer)
            }.onFailure { Log.w("Colors", "capture-proof layer failed", it) }.getOrNull()
            if (layer == null) {
                onLost()
                return
            }
            child = layer
            ready = true
            onReady(layer.surface, null)
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        if (ready) {
            ready = false
            onLost()
        }
        child?.release()
        child = null
    }

    fun release() {
        view.holder.removeCallback(this)
        ready = false
        child?.release()
        child = null
        runCatching { wm.removeViewImmediate(view) }
    }
}

/** A SurfaceFlinger layer stacked on top of a SurfaceView, created with the do-not-capture marker. */
private class ChildLayer(val surface: Surface, private val destroy: () -> Unit) {
    fun release() {
        surface.release()
        runCatching(destroy)
    }

    companion object {
        @RequiresApi(29)
        fun onQ(parent: SurfaceView, screen: Point, buffer: Point): ChildLayer {
            val builder = SurfaceControl.Builder()
                .setName("Colors filter")
                .setParent(parent.surfaceControl)
                .setBufferSize(buffer.x, buffer.y)
                .setFormat(PixelFormat.RGBA_8888)
            check(HiddenApi.dontScreenshot(builder, Process.myUid())) { "no capture exclusion" }
            val sc = builder.build()
            SurfaceControl.Transaction()
                .setLayer(sc, 1)
                .setVisibility(sc, true)
                .setGeometry(
                    sc,
                    Rect(0, 0, buffer.x, buffer.y),
                    Rect(0, 0, screen.x, screen.y),
                    Surface.ROTATION_0,
                )
                .use { it.apply() }
            return ChildLayer(Surface(sc)) {
                SurfaceControl.Transaction().reparent(sc, null).use { it.apply() }
                sc.release()
            }
        }

        /** Android 9: SurfaceControl exists but is entirely hidden, so everything is reflective. */
        @SuppressLint("SoonBlockedPrivateApi")
        fun onPie(parent: SurfaceView, screen: Point, buffer: Point): ChildLayer {
            val int = Int::class.javaPrimitiveType
            val float = Float::class.javaPrimitiveType
            val root = View::class.java.getMethod("getViewRootImpl").invoke(parent)!!
            val rootSurface = root.javaClass.getField("mSurface").get(root) as Surface
            val sessionClass = Class.forName("android.view.SurfaceSession")
            val session = sessionClass.getConstructor(Surface::class.java).newInstance(rootSurface)
            val builder = Class.forName("android.view.SurfaceControl\$Builder")
                .getConstructor(sessionClass).newInstance(session)
            val b = builder.javaClass
            b.getMethod("setName", String::class.java).invoke(builder, "Colors filter")
            b.getMethod("setSize", int, int).invoke(builder, buffer.x, buffer.y)
            b.getMethod("setFormat", int).invoke(builder, PixelFormat.RGBA_8888)
            check(HiddenApi.dontScreenshot(builder, Process.myUid())) { "no capture exclusion" }
            val sc = b.getMethod("build").invoke(builder)!!
            val c = sc.javaClass
            c.getMethod("openTransaction").invoke(null)
            try {
                c.getMethod("setLayer", int).invoke(sc, 1)
                c.getMethod("setMatrix", float, float, float, float)
                    .invoke(sc, screen.x / buffer.x.toFloat(), 0f, 0f, screen.y / buffer.y.toFloat())
                c.getMethod("show").invoke(sc)
            } finally {
                c.getMethod("closeTransaction").invoke(null)
            }
            val surface = Surface::class.java.getConstructor().newInstance()
            Surface::class.java.getMethod("copyFrom", c).invoke(surface, sc)
            return ChildLayer(surface) {
                c.getMethod("destroy").invoke(sc)
                sessionClass.getMethod("kill").invoke(session)
            }
        }
    }
}

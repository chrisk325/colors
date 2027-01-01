package app.colors.tuner.engine

import android.os.Build
import android.util.Log
import android.view.Display
import android.view.SurfaceControl
import org.lsposed.hiddenapibypass.HiddenApiBypass

/**
 * The handful of non-SDK calls needed to keep our own overlay out of our own screen capture.
 * Android has the concept (the system uses it for rounded-corner overlays) but no public API.
 */
object HiddenApi {
    private const val TAG = "Colors"

    /** SurfaceControl.METADATA_WINDOW_TYPE and WINDOW_TYPE_DONT_SCREENSHOT, Android 9 to 11. */
    private const val METADATA_WINDOW_TYPE = 2
    private const val WINDOW_TYPE_DONT_SCREENSHOT = 441731
    private const val DISPLAY_TYPE_EXTERNAL = 2

    init {
        if (Build.VERSION.SDK_INT >= 28) {
            runCatching { HiddenApiBypass.addHiddenApiExemptions("Landroid/view/") }
                .onFailure { Log.w(TAG, "hidden API exemption failed", it) }
        }
    }

    /** Android 12+. */
    fun skipScreenshot(sc: SurfaceControl): Boolean = runCatching {
        val t = SurfaceControl.Transaction()
        SurfaceControl.Transaction::class.java
            .getMethod("setSkipScreenshot", SurfaceControl::class.java, Boolean::class.javaPrimitiveType)
            .invoke(t, sc, true)
        t.apply()
        t.close()
    }.onFailure { Log.w(TAG, "setSkipScreenshot unavailable", it) }.isSuccess

    /** Android 9 takes (windowType, ownerUid); Android 10 and 11 take (key, value). */
    fun dontScreenshot(builder: Any, uid: Int): Boolean = runCatching {
        val int = Int::class.javaPrimitiveType
        val m = builder.javaClass.getMethod("setMetadata", int, int)
        if (Build.VERSION.SDK_INT == 28) {
            m.invoke(builder, WINDOW_TYPE_DONT_SCREENSHOT, uid)
        } else {
            m.invoke(builder, METADATA_WINDOW_TYPE, WINDOW_TYPE_DONT_SCREENSHOT)
        }
    }.onFailure { Log.w(TAG, "setMetadata unavailable", it) }.isSuccess

    /**
     * Up to Android 12 the flag means "primary display only". From 12L on it means "internal
     * display only", and some HDMI boxes report their only display as external: there the overlay
     * would vanish from the real screen too.
     */
    fun hidesFromScreenToo(display: Display): Boolean = Build.VERSION.SDK_INT >= 32 && runCatching {
        Display::class.java.getMethod("getType").invoke(display) as Int == DISPLAY_TYPE_EXTERNAL
    }.getOrDefault(false)
}

package app.colors.tuner.service

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.UiModeManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.Build
import android.os.Process
import android.provider.Settings as SystemSettings
import android.view.Display
import android.view.InputDevice
import android.view.WindowManager
import app.colors.tuner.data.CaptureMode
import app.colors.tuner.engine.Capabilities
import app.colors.tuner.engine.HiddenApi
import app.colors.tuner.engine.OverlayHost
import app.colors.tuner.engine.Su

/** Questions about the device and about what the user has granted. */
object Device {
    fun isTv(context: Context): Boolean {
        val ui = context.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager
        val pm = context.packageManager
        return ui.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
            // Cheap boxes and projectors often run tablet Android without a touchscreen.
            !hasTouch(context)
    }

    private fun hasTouch(context: Context) =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)

    /**
     * Whether taps or clicks can land on the overlay. Asks for real input devices, because many TV
     * boxes declare a touchscreen they do not have, while their remotes may well contain a mouse.
     */
    fun hasPointer(): Boolean = InputDevice.getDeviceIds().any { id ->
        val d = InputDevice.getDevice(id) ?: return@any false
        !d.isVirtual && (
            d.supportsSource(InputDevice.SOURCE_TOUCHSCREEN) || d.supportsSource(InputDevice.SOURCE_MOUSE) ||
                d.supportsSource(InputDevice.SOURCE_STYLUS)
            )
    }

    fun capabilities(context: Context, rooted: Boolean): Capabilities {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory = ActivityManager.MemoryInfo().also(am::getMemoryInfo)
        return Capabilities(
            sdk = Build.VERSION.SDK_INT,
            lowRam = am.isLowRamDevice || memory.totalMem < LOW_RAM_BYTES,
            cores = Runtime.getRuntime().availableProcessors(),
            rooted = rooted,
            hardwareGpu = gpuName.let { n -> SOFTWARE_GPUS.none { n.contains(it, ignoreCase = true) } },
        )
    }

    /** GL renderer string, read once through a throw-away pbuffer context. */
    val gpuName: String by lazy { runCatching(::queryGpu).getOrNull() ?: "unknown" }

    private fun queryGpu(): String? {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2)
        if (!EGL14.eglInitialize(display, v, 0, v, 1)) return null
        val configs = arrayOfNulls<EGLConfig>(1)
        EGL14.eglChooseConfig(
            display,
            intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE),
            0, configs, 0, 1, v, 0,
        )
        val config = configs[0] ?: return null
        val oldContext = EGL14.eglGetCurrentContext()
        val oldDraw = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW)
        val oldRead = EGL14.eglGetCurrentSurface(EGL14.EGL_READ)
        val context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )
        val surface = EGL14.eglCreatePbufferSurface(
            display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0,
        )
        try {
            if (!EGL14.eglMakeCurrent(display, surface, surface, context)) return null
            return GLES20.glGetString(GLES20.GL_RENDERER)
        } finally {
            EGL14.eglMakeCurrent(display, oldDraw, oldRead, oldContext)
            EGL14.eglDestroySurface(display, surface)
            EGL14.eglDestroyContext(display, context)
        }
    }

    fun overlayHost(context: Context): OverlayHost? {
        FilterAccessibilityService.instance.value?.let {
            return OverlayHost(it, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, trusted = true)
        }
        if (!SystemSettings.canDrawOverlays(context)) return null
        @Suppress("DEPRECATION")
        val type = if (Build.VERSION.SDK_INT >= 26) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_SYSTEM_OVERLAY
        }
        return OverlayHost(context.applicationContext, type, trusted = false)
    }

    fun accessibilityEnabled(context: Context): Boolean {
        val me = ComponentName(context, FilterAccessibilityService::class.java)
        val list = SystemSettings.Secure.getString(
            context.contentResolver, SystemSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ).orEmpty()
        return list.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    /** "project_media" skips the capture dialog and, on Android 15+, keeps capture alive through the lock screen. */
    fun captureWithoutAsking(context: Context) = opAllowed(context, "android:project_media")

    fun usageAccess(context: Context) = opAllowed(context, AppOpsManager.OPSTR_GET_USAGE_STATS)

    private fun opAllowed(context: Context, op: String): Boolean = runCatching {
        val ops = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(op, Process.myUid(), context.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(op, Process.myUid(), context.packageName)
        }
        mode == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    fun singleAppCapture(context: Context, mode: CaptureMode): Boolean {
        if (Build.VERSION.SDK_INT < 34) return false
        return when (mode) {
            CaptureMode.SingleApp -> true
            CaptureMode.Screen -> false
            CaptureMode.Auto -> {
                val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
                HiddenApi.hidesFromScreenToo(dm.getDisplay(Display.DEFAULT_DISPLAY))
            }
        }
    }

    /** Commands that grant everything at once, for adb or a root shell. */
    fun grantCommands(context: Context): List<String> {
        val pkg = context.packageName
        val service = ComponentName(context, FilterAccessibilityService::class.java).flattenToString()
        return listOf(
            "appops set $pkg SYSTEM_ALERT_WINDOW allow",
            "appops set $pkg PROJECT_MEDIA allow",
            "appops set $pkg GET_USAGE_STATS allow",
            // Append to whatever accessibility services are already in use.
            "L=\$(settings get secure enabled_accessibility_services); case \"\$L\" in null|\"\") L=;; *) L=\"\$L:\";; esac; " +
                "case \"\$L\" in *$pkg/*) ;; *) settings put secure enabled_accessibility_services \"\$L$service\";; esac",
            "settings put secure accessibility_enabled 1",
        )
    }

    fun grantAllAsRoot(context: Context): Boolean =
        Su.run(grantCommands(context).joinToString("\n")) != null

    private const val LOW_RAM_BYTES = 2_200_000_000L
    private val SOFTWARE_GPUS = listOf("swiftshader", "llvmpipe", "softpipe", "PixelFlinger")
}

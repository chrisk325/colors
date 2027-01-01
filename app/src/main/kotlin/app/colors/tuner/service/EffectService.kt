package app.colors.tuner.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.Display
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import app.colors.tuner.R
import app.colors.tuner.data.Config
import app.colors.tuner.data.Layer
import app.colors.tuner.data.Method
import app.colors.tuner.data.Processor
import app.colors.tuner.data.Quality
import app.colors.tuner.data.Settings
import app.colors.tuner.engine.Active
import app.colors.tuner.engine.Capabilities
import app.colors.tuner.engine.EngineState
import app.colors.tuner.engine.Kernel
import app.colors.tuner.engine.LiveFilter
import app.colors.tuner.engine.LiveOptions
import app.colors.tuner.engine.OverlayHost
import app.colors.tuner.engine.Planner
import app.colors.tuner.engine.Renderer
import app.colors.tuner.engine.RootMatrix
import app.colors.tuner.engine.Su
import app.colors.tuner.engine.Tint
import app.colors.tuner.engine.TintOverlay
import app.colors.tuner.engine.realSize
import app.colors.tuner.ui.MainActivity
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Owns whichever renderer is active and switches between them as settings and apps change. */
class EffectService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())
    private lateinit var settings: Settings
    private lateinit var displays: DisplayManager
    private lateinit var poller: Foreground.UsagePoller

    private var caps: Capabilities? = null
    private var projection: MediaProjection? = null
    private var singleApp = false
    private var capturedVisible = true
    private var live: LiveFilter? = null
    private var root: RootMatrix? = null
    private var tint: TintOverlay? = null
    private var tintKey: Any? = null
    private var screenOn = true
    private var autoStep = 0
    private var slowSeconds = 0
    private var gpuBroken = false
    private var hdrBroken = false
    private var failedOptions: LiveOptions? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        settings = Settings.get(this)
        displays = getSystemService(DISPLAY_SERVICE) as DisplayManager
        poller = Foreground.UsagePoller(this)
        displays.registerDisplayListener(displayListener, main)
        ContextCompat.registerReceiver(
            this, screenReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            settings.wasRunning = false
            // A stop can be delivered to a fresh process, where startForeground is still owed.
            goForeground(capturing = false)
            stopSelf()
            return START_NOT_STICKY
        }
        val data = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_DATA, Intent::class.java) }
        if (!goForeground(capturing = data != null)) {
            stopSelf()
            return START_NOT_STICKY
        }
        settings.wasRunning = true
        EngineState.update { it.copy(running = true, error = null, needsCapture = false) }
        if (data != null) openProjection(intent.getIntExtra(EXTRA_RESULT, 0), data)
        failedOptions = null
        prepare()
        return if (projection == null) START_STICKY else START_NOT_STICKY
    }

    private var observing = false

    /** Root detection and the GPU query may block, so they happen off the main thread. */
    private fun prepare() {
        if (observing) {
            reconcile()
            return
        }
        observing = true
        thread(name = "colors-probe") {
            val method = settings.config.value.method
            val rooted = (method == Method.Auto || method == Method.Root) && Su.granted()
            val found = Device.capabilities(this, rooted)
            main.post {
                caps = found
                observe()
            }
        }
    }

    private fun observe() {
        scope.launch {
            combine(settings.config, Foreground.app, FilterAccessibilityService.instance) { c, f, _ -> c to f }
                .collect { reconcile() }
        }
        // Root may be needed later if the user switches method while running.
        scope.launch {
            var last = settings.config.value.method
            settings.config.collect { c ->
                if (c.method == last) return@collect
                last = c.method
                failedOptions = null
                val known = caps
                if (c.method == Method.Root && known?.rooted == false) {
                    thread(name = "colors-probe") {
                        val granted = Su.granted()
                        main.post {
                            caps = known.copy(rooted = granted)
                            reconcile()
                        }
                    }
                }
            }
        }
    }

    private fun openProjection(result: Int, data: Intent) {
        closeProjection()
        singleApp = Device.singleAppCapture(this, settings.config.value.capture)
        capturedVisible = true
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        try {
            val p = manager.getMediaProjection(result, data) ?: return
            p.registerCallback(ProjectionCallback(p), main)
            projection = p
            live = LiveFilter(this, p, liveEvents)
        } catch (e: RuntimeException) {
            Log.w(TAG, "projection rejected", e)
            EngineState.update { it.copy(needsCapture = true) }
        }
    }

    private fun closeProjection() {
        live?.release()
        live = null
        projection?.let { p ->
            projection = null
            runCatching { p.stop() }
        }
    }

    private inner class ProjectionCallback(private val owner: MediaProjection) : MediaProjection.Callback() {
        override fun onStop() {
            if (projection !== owner) return
            live?.release()
            live = null
            projection = null
            reconcile()
        }

        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            if (projection !== owner || !singleApp) return
            capturedVisible = isVisible
            reconcile()
        }
    }

    /** Brings reality in line with settings, foreground app, permissions and screen state. */
    private fun reconcile() {
        val caps = caps ?: return
        val config = settings.config.value
        val foreground = Foreground.app.value
        val effects = config.effectsFor(foreground)
        val a11y = FilterAccessibilityService.instance.value != null
        poller.set(screenOn && !a11y && config.rules.isNotEmpty() && Device.usageAccess(this))

        val host = Device.overlayHost(this)
        var renderer = if (screenOn) Planner.renderer(config.method, effects, caps) else Renderer.None
        var error: String? = null
        var needsCapture = false
        if (renderer == Renderer.Root && !caps.rooted) {
            renderer = Renderer.None
            error = "Root was not granted, so the colour matrix cannot be used."
        }
        if (renderer == Renderer.Live && projection == null) {
            renderer = Renderer.None
            needsCapture = true
        }
        if (renderer == Renderer.Live && singleApp && !capturedVisible) renderer = Renderer.None
        if ((renderer == Renderer.Live || renderer == Renderer.Tint) && host == null) {
            renderer = Renderer.None
            error = "Allow the overlay in Setup so that the filter can be shown."
        }

        if (renderer != Renderer.Tint) hideTint()
        if (renderer != Renderer.Live) live?.hide()
        if (renderer != Renderer.Root) releaseRoot()

        val note = if (renderer == Renderer.Tint && !Tint.canShow(effects)) {
            "The light overlay can only dim and soften. Use the live filter for the other effects."
        } else {
            null
        }
        EngineState.update { it.copy(foreground = foreground, needsCapture = needsCapture, note = note) }
        when (renderer) {
            Renderer.None -> publish(Active.Idle, error)
            Renderer.Tint -> showTint(host!!, Tint.of(effects))
            Renderer.Root -> showRoot(Kernel.matrixOnly(effects))
            Renderer.Live -> showLive(host!!, config, caps, Kernel.of(effects))
        }
        updateNotification(needsCapture)
    }

    private fun publish(active: Active, error: String?) = EngineState.update {
        it.copy(active = active, error = error, size = null, fps = 0f, frameMs = 0f)
    }

    private fun showTint(host: OverlayHost, value: Tint) {
        val size = realSize(displays.getDisplay(Display.DEFAULT_DISPLAY))
        val key = listOf(host, size)
        if (tint == null || tintKey != key) {
            hideTint()
            tint = runCatching { TintOverlay(host, size, host.maxWindowAlpha(Device.hasPointer())) }
                .onFailure { Log.w(TAG, "overlay rejected", it) }.getOrNull()
            tintKey = key
        }
        tint?.show(value)
        publish(Active.Tint, if (tint == null) "The system refused the overlay window." else null)
    }

    private fun hideTint() {
        tint?.release()
        tint = null
    }

    private fun showRoot(kernel: Kernel) {
        val matrix = root ?: RootMatrix().also { root = it }
        matrix.apply(kernel) { ok ->
            main.post {
                if (root === matrix && !ok) publish(Active.Idle, "SurfaceFlinger refused the colour matrix on this firmware.")
            }
        }
        publish(Active.Root, null)
    }

    private fun releaseRoot() {
        root?.release()
        root = null
    }

    private fun showLive(host: OverlayHost, config: Config, caps: Capabilities, kernel: Kernel) {
        val filter = live ?: return
        val cpu = gpuBroken || config.processor == Processor.Cpu
        val size = realSize(displays.getDisplay(Display.DEFAULT_DISPLAY))
        val (w, h) = Planner.bufferSize(size.x, size.y, config.quality, cpu, caps.lowRam, config.layer, autoStep)
        val options = LiveOptions(
            cpu = cpu,
            correction = config.layer == Layer.Correction,
            buffer = Point(w, h),
            fpsCap = Planner.fpsCap(config.fpsCap, caps.lowRam),
            extended = config.hdrOutput && !cpu && !hdrBroken && !singleApp && hdrOutputAvailable(displays),
            hideFromCapture = !singleApp,
            windowAlpha = host.maxWindowAlpha(Device.hasPointer()),
        )
        // Do not hammer a device that just refused exactly this.
        if (options == failedOptions) return
        filter.show(host, options, kernel)
    }

    /** A still screen draws nothing, so the last reading would otherwise stay up forever. */
    private val clearStats = Runnable { EngineState.update { it.copy(fps = 0f, frameMs = 0f) } }

    private val liveEvents = object : LiveFilter.Events {
        override fun onRunning(options: LiveOptions) = EngineState.update {
            it.copy(
                active = if (options.cpu) Active.Cpu else Active.Gpu,
                size = "${options.buffer.x} x ${options.buffer.y}",
                error = null,
                note = if (options.windowAlpha < 1f) {
                    "Running at 80% strength. Turn on the accessibility service in Setup for full strength."
                } else {
                    it.note
                },
            )
        }

        override fun onStats(fps: Float, frameMs: Float) {
            EngineState.update { it.copy(fps = fps, frameMs = frameMs) }
            main.removeCallbacks(clearStats)
            main.postDelayed(clearStats, 2500)
            if (settings.config.value.quality != Quality.Auto || autoStep >= Planner.AUTO_STEPS.lastIndex) return
            slowSeconds = if (frameMs > Planner.SLOW_FRAME_MS) slowSeconds + 1 else 0
            if (slowSeconds >= 3) {
                slowSeconds = 0
                autoStep++
                reconcile()
            }
        }

        override fun onFailed(message: String, options: LiveOptions) {
            Log.w(TAG, "live filter failed: $message ($options)")
            when {
                // Degrade step by step: plain SDR output, then the CPU, then give up.
                options.extended -> hdrBroken = true
                !options.cpu && GPU_WORDS.any { message.contains(it) } -> gpuBroken = true
                else -> {
                    failedOptions = options
                    publish(Active.Idle, message)
                    return
                }
            }
            main.post { reconcile() }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY) return
            val size = realSize(displays.getDisplay(displayId))
            if (size == lastSize) return
            lastSize = size
            failedOptions = null
            reconcile()
        }
    }
    private var lastSize: Point? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> screenOn = false
                Intent.ACTION_SCREEN_ON -> screenOn = true
                Intent.ACTION_USER_PRESENT -> {
                    // Android 15+ ends capture on the lock screen. Come back silently if we may.
                    if (EngineState.flow.value.needsCapture && Device.captureWithoutAsking(context)) {
                        Startup.askForCapture(context)
                    }
                }
            }
            reconcile()
        }
    }

    private fun goForeground(capturing: Boolean): Boolean = try {
        val type = when {
            Build.VERSION.SDK_INT >= 29 && (capturing || projection != null) -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            Build.VERSION.SDK_INT >= 34 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            else -> 0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(false), type)
        true
    } catch (e: RuntimeException) {
        Log.w(TAG, "startForeground refused", e)
        EngineState.update { it.copy(running = false, error = "Android did not let the filter start. Open the app and try again.") }
        false
    }

    private var notifiedCapture = false

    private fun updateNotification(needsCapture: Boolean) {
        if (needsCapture == notifiedCapture) return
        notifiedCapture = needsCapture
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_ID, notification(needsCapture))
    }

    private fun notification(needsCapture: Boolean): Notification {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW)
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
        val immutable = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val target = if (needsCapture) CaptureConsentActivity::class.java else MainActivity::class.java
        val open = PendingIntent.getActivity(
            this, if (needsCapture) 1 else 0, Intent(this, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), immutable,
        )
        val stop = PendingIntent.getService(this, 2, Intent(this, EffectService::class.java).setAction(ACTION_STOP), immutable)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_contrast)
            .setContentTitle(getString(if (needsCapture) R.string.notification_resume else R.string.notification_on))
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, getString(R.string.turn_off), stop)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        main.removeCallbacksAndMessages(null)
        poller.set(false)
        displays.unregisterDisplayListener(displayListener)
        unregisterReceiver(screenReceiver)
        hideTint()
        closeProjection()
        releaseRoot()
        EngineState.update { EngineState(error = it.error) }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "Colors"
        private const val ACTION_STOP = "app.colors.tuner.STOP"
        private const val EXTRA_RESULT = "result"
        private const val EXTRA_DATA = "data"
        private const val CHANNEL = "filter"
        private const val NOTIFICATION_ID = 1
        private val GPU_WORDS = listOf("GPU", "GL")

        fun start(context: Context, result: Int = 0, data: Intent? = null) {
            val intent = Intent(context, EffectService::class.java)
            if (data != null) intent.putExtra(EXTRA_RESULT, result).putExtra(EXTRA_DATA, data)
            runCatching { ContextCompat.startForegroundService(context, intent) }.onFailure {
                Log.w(TAG, "start refused", it)
                EngineState.update { s -> s.copy(error = "Android blocked starting from the background. Open the app and switch it on.") }
            }
        }

        fun stop(context: Context) {
            Settings.get(context).wasRunning = false
            context.stopService(Intent(context, EffectService::class.java))
        }

        /** True when the screen can show highlights brighter than SDR white. */
        fun hdrOutputAvailable(displays: DisplayManager): Boolean =
            Build.VERSION.SDK_INT >= 34 && displays.getDisplay(Display.DEFAULT_DISPLAY).isHdrSdrRatioAvailable
    }
}

package app.colors.tuner.service

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Package name of the app in front, from accessibility events or, failing that, usage stats. */
object Foreground {
    private val current = MutableStateFlow<String?>(null)
    val app: StateFlow<String?> = current

    /**
     * Keyboards, toasts, dialogs of the system UI and so on also raise window events. Only real
     * activities count, which keeps an app's rule in force while such things are on top of it.
     */
    fun onWindow(context: Context, pkg: String, cls: String?) {
        if (pkg == current.value || cls == null) return
        val isActivity = runCatching { context.packageManager.getActivityInfo(ComponentName(pkg, cls), 0) }.isSuccess
        if (isActivity) current.value = pkg
    }

    /** Polls once a second; only used when there are per-app rules and no accessibility service. */
    class UsagePoller(context: Context) {
        private val stats = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        private val handler = Handler(Looper.getMainLooper())
        private val event = UsageEvents.Event()
        private var since = 0L
        private var running = false

        fun set(active: Boolean) {
            if (active == running) return
            running = active
            handler.removeCallbacks(tick)
            if (active) {
                since = System.currentTimeMillis() - 60_000
                handler.post(tick)
            }
        }

        private val tick = object : Runnable {
            override fun run() {
                if (!running) return
                val now = System.currentTimeMillis()
                val events = runCatching { stats.queryEvents(since, now) }.getOrNull()
                var latest: String? = null
                while (events != null && events.getNextEvent(event)) {
                    @Suppress("DEPRECATION") // Same value as ACTIVITY_RESUMED, which is API 29.
                    if (event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) latest = event.packageName
                }
                since = now
                latest?.let { current.value = it }
                handler.postDelayed(this, 1000)
            }
        }
    }
}

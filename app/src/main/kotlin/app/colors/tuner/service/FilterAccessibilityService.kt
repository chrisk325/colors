package app.colors.tuner.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Gives us a trusted overlay (touches pass through at full opacity) and tells which app is in
 * front. It cannot read window content: that capability is not requested.
 */
class FilterAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        current.value = this
        Startup.resume(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        Foreground.onWindow(this, event.packageName?.toString() ?: return, event.className?.toString())
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        current.value = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        current.value = null
        super.onDestroy()
    }

    companion object {
        private val current = MutableStateFlow<FilterAccessibilityService?>(null)
        val instance: StateFlow<FilterAccessibilityService?> = current
    }
}

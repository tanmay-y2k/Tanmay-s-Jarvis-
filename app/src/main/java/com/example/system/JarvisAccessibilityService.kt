package com.example.system

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import java.lang.ref.WeakReference

/**
 * Optional AccessibilityService used exclusively for explicit user-requested global system actions:
 * - "open power menu" -> GLOBAL_ACTION_POWER_DIALOG
 * - "open recent apps" -> GLOBAL_ACTION_RECENTS
 * - "close this app" / "go home" -> GLOBAL_ACTION_HOME / GLOBAL_ACTION_BACK
 *
 * Privacy guarantee: Thia NEVER inspects, stores, or uploads screen content.
 */
class JarvisAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Intentionally no-op: Thia never inspects or collects screen content.
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instanceRef?.get() === this) {
            instanceRef = null
        }
        super.onDestroy()
    }

    companion object {
        @Volatile
        private var instanceRef: WeakReference<JarvisAccessibilityService>? = null

        fun isConnected(): Boolean = instanceRef?.get() != null

        fun openPowerMenu(): Boolean {
            val service = instanceRef?.get() ?: return false
            return service.performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
        }

        fun openRecents(): Boolean {
            val service = instanceRef?.get() ?: return false
            return service.performGlobalAction(GLOBAL_ACTION_RECENTS)
        }

        fun performHome(): Boolean {
            val service = instanceRef?.get() ?: return false
            return service.performGlobalAction(GLOBAL_ACTION_HOME)
        }

        fun performBack(): Boolean {
            val service = instanceRef?.get() ?: return false
            return service.performGlobalAction(GLOBAL_ACTION_BACK)
        }
    }
}

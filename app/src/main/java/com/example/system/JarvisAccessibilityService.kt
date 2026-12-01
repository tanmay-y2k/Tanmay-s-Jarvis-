package com.example.system

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import java.lang.ref.WeakReference

/**
 * Optional AccessibilityService used exclusively to open Android's native Power Menu dialog
 * when the user says "open power menu".
 *
 * NOTE: Android does not permit normal apps to directly power off or power on a device.
 * Opening the system power dialog is the official, policy-respecting accessibility action.
 */
class JarvisAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Intentionally no-op: Jarvis never inspects or collects screen content.
    }

    override fun onInterrupt() {
        // Nothing to clean up
    }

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

        /**
         * Triggers Android's native Power Menu overlay (Shutdown / Restart / Emergency).
         * Returns true if the AccessibilityService is active and handled the action.
         */
        fun openPowerMenu(): Boolean {
            val service = instanceRef?.get() ?: return false
            return service.performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
        }
    }
}

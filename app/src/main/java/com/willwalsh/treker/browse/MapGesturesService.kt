package com.willwalsh.treker.browse

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Rect
import android.graphics.Region
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import androidx.compose.runtime.mutableStateOf

/**
 * Makes the map browsing area a direct touch area, the way TapType does for its keyboard:
 * while the area is on screen, touches that start inside it skip the screen reader's touch
 * exploration and gestures and go straight to BlindExplorer. TalkBack or SandFly carry on as
 * usual everywhere else. It reads nothing on the screen.
 */
class MapGesturesService : AccessibilityService() {
    override fun onServiceConnected() {
        instance = this
        running.value = true
        apply()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        clearRegion()
        instance = null
        running.value = false
        return super.onUnbind(intent)
    }

    private fun clearRegion() = setRegion(Region())

    private fun setRegion(r: Region) {
        if (Build.VERSION.SDK_INT < 30) return
        runCatching { setTouchExplorationPassthroughRegion(Display.DEFAULT_DISPLAY, r) }
        runCatching { setGestureDetectionPassthroughRegion(Display.DEFAULT_DISPLAY, r) }
    }

    companion object {
        private var instance: MapGesturesService? = null
        private var pad: Rect? = null
        private val main = Handler(Looper.getMainLooper())

        /** True while the service is turned on in Accessibility settings and connected. */
        val running = mutableStateOf(false)

        /** The map browsing area's place on screen, or null when it isn't showing. */
        fun setPad(rect: Rect?) {
            main.post { pad = rect?.takeIf { !it.isEmpty }; apply() }
        }

        private fun apply() {
            val s = instance ?: return
            val r = pad
            s.setRegion(if (r == null) Region() else Region(r))
        }

        /** Whether the service is switched on, even before it connects. */
        fun enabled(context: Context): Boolean {
            val list = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            return list.split(':').any { it.startsWith(context.packageName + "/") && it.endsWith("MapGesturesService") }
        }
    }
}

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
    /** The screen going off takes the area away, so the lock screen is never affected. */
    private val screenOff = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context?, i: android.content.Intent?) {
            if (i?.action == android.content.Intent.ACTION_SCREEN_OFF) { inFront = false; apply() }
        }
    }

    override fun onServiceConnected() {
        instance = this
        running.value = true
        runCatching { registerReceiver(screenOff, android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF)) }
        apply()
    }

    /**
     * Whenever another app, the lock screen, the notification shade or a system dialog comes to the front,
     * the area is taken away straight away, whatever BlindExplorer's own screen last said. It only comes
     * back when BlindExplorer is in front again. Without this, the area could stay set over another app,
     * and touches there would stop reaching the screen reader, so the phone would seem stuck.
     */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val ours = pkg == packageName
        if (ours != inFront) {
            com.willwalsh.treker.diag.AppLog.i("MapGestures", if (ours) "BlindExplorer in front" else "Area off: $pkg in front")
            inFront = ours; apply()
        }
    }

    override fun onInterrupt() { clearRegion() }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        clearRegion()
        runCatching { unregisterReceiver(screenOff) }
        instance = null
        running.value = false
        return super.onUnbind(intent)
    }

    override fun onDestroy() { clearRegion(); instance = null; running.value = false; super.onDestroy() }

    private fun clearRegion() = setRegion(Region())

    private fun setRegion(r: Region) {
        if (Build.VERSION.SDK_INT < 30) return
        runCatching { setTouchExplorationPassthroughRegion(Display.DEFAULT_DISPLAY, r) }
        runCatching { setGestureDetectionPassthroughRegion(Display.DEFAULT_DISPLAY, r) }
    }

    companion object {
        private var instance: MapGesturesService? = null
        private var pad: Rect? = null
        /** Whether BlindExplorer is the app in front, as far as the last window change said. */
        @Volatile private var inFront = true
        private val main = Handler(Looper.getMainLooper())

        /** True while the service is turned on in Accessibility settings and connected. */
        val running = mutableStateOf(false)

        /** The map browsing area's place on screen, or null when it isn't showing. */
        fun setPad(rect: Rect?) {
            // The area only reports itself while BlindExplorer's window has focus, so that also means it's in front
            // again, for instance after the keyboard or a screen reader menu closes over it.
            main.post { pad = rect?.takeIf { !it.isEmpty }; if (pad != null) inFront = true; apply() }
        }

        private fun apply() {
            val s = instance ?: return
            val r = pad?.takeIf { inFront }
            s.setRegion(if (r == null) Region() else Region(r))
        }

        /** Whether the service is switched on, even before it connects. */
        fun enabled(context: Context): Boolean {
            val list = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            return list.split(':').any { it.startsWith(context.packageName + "/") && it.endsWith("MapGesturesService") }
        }
    }
}

package com.willwalsh.treker.ui

import com.willwalsh.treker.tr

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.ViewCompat
import com.willwalsh.treker.TrekerApp
import com.willwalsh.treker.browse.MapGesturesService
import kotlinx.coroutines.launch
import kotlin.math.abs

@Composable
fun BrowseScreen() {
    val app = LocalContext.current.applicationContext as TrekerApp
    val walker = app.walker
    val scope = rememberCoroutineScope()

    // Opening this tab starts browsing from where you are, or from a place you chose.
    val from = AppNav.browseFrom.value
    LaunchedEffect(from) {
        if (from != null) {
            AppNav.browseFrom.value = null
            walker.startAt(from.pos, from.name)
        } else if (walker.position.value == null) {
            val here = app.location.fix.value?.pos
            if (here == null) app.speaker.say(tr("Waiting for GPS to start map browsing."), true)
            else walker.startAt(here)
        }
    }

    fun act(f: () -> Unit) {
        f()
        if (walker.needsReload) scope.launch { walker.reloadAround() }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        BigButton(tr("Start from my location")) {
            val here = app.location.fix.value?.pos
            if (here == null) app.speaker.say(tr("No GPS position yet."), true)
            else scope.launch { walker.startAt(here) }
        }
        Text(walker.description.value, fontSize = 18.sp, modifier = Modifier.padding(vertical = 8.dp))
        val ctx = LocalContext.current
        if (!MapGesturesService.running.value && android.os.Build.VERSION.SDK_INT >= 30) {
            Text(tr("To swipe here with TalkBack or SandFly on, turn on BlindExplorer map gestures in your phone's accessibility settings. Until then, use the screen reader's actions on the map browsing area."), fontSize = 16.sp)
            BigButton(tr("Turn on map gestures")) {
                runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
        }
        BigButton(tr("Report a problem here")) {
            val p = walker.position.value
            if (p == null) app.speaker.say(tr("Map browsing hasn't started."), true)
            else AppNav.report.value = ReportRequest(p, heard = walker.description.value)
        }
        AndroidView(
            modifier = Modifier.fillMaxWidth().weight(1f),
            factory = { ctx ->
                SwipePad(ctx,
                    up = { act { walker.forward() } },
                    upWithPlaces = { scope.launch { walker.forwardWithPlaces(); if (walker.needsReload) walker.reloadAround() } },
                    down = { act { walker.turnAround() } },
                    left = { act { walker.turn(left = true) } },
                    right = { act { walker.turn(left = false) } },
                    tap = { scope.launch { walker.describe() } },
                    hold = { scope.launch { walker.nearbyPlaces() } },
                    doubleTap = { scope.launch { walker.saveHere() } },
                    report = {
                        walker.position.value?.let { AppNav.report.value = ReportRequest(it, heard = walker.description.value) }
                    },
                    detail = { what -> walker.placeDetail(what, ctx as? android.app.Activity) },
                )
            },
        )
    }
}

/**
 * The swipe area for map browsing. With BlindExplorer map gestures turned on, it's a direct touch
 * area: swipes and taps inside it reach BlindExplorer instead of the screen reader. The same moves
 * are also screen reader actions on the area, as a backup.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class SwipePad(
    context: Context,
    private val up: () -> Unit, private val upWithPlaces: () -> Unit, private val down: () -> Unit,
    private val left: () -> Unit, private val right: () -> Unit,
    private val tap: () -> Unit, private val hold: () -> Unit, private val doubleTap: () -> Unit,
    private val report: () -> Unit,
    /** In a list of points of interest: "hours", "call" or "website" for the place you're on. */
    private val detail: (String) -> Unit = {},
) : View(context) {

    private val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { if (!twoFingers) tap(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean { if (!twoFingers) doubleTap(); return true }
        override fun onLongPress(e: MotionEvent) { if (!twoFingers) hold() }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (twoFingers) return true
            val start = e1 ?: return false
            val dx = e2.x - start.x; val dy = e2.y - start.y
            if (abs(dx) < 60 && abs(dy) < 60) return false
            if (abs(dy) > abs(dx)) { if (dy < 0) up() else down() } else { if (dx < 0) left() else right() }
            return true
        }
    })

    // A two-finger swipe up: forward, with the points of interest on the way (holding the Trek's 2 key).
    private var twoFingers = false
    private var twoStartY = 0f

    init {
        contentDescription = tr("Map browsing area. Swipe up to move forward to the next intersection, two fingers up to hear the points of interest on the way. Swipe left or right to go through the streets here, down to turn around. Tap for Where am I, long press for nearby places, double tap to save this spot to Favorites.")
        isFocusable = true
        setBackgroundColor(0xFF101820.toInt())
        ViewCompat.addAccessibilityAction(this, tr("Move forward")) { _, _ -> up(); true }
        ViewCompat.addAccessibilityAction(this, tr("Move forward with points of interest")) { _, _ -> upWithPlaces(); true }
        ViewCompat.addAccessibilityAction(this, tr("Turn around")) { _, _ -> down(); true }
        ViewCompat.addAccessibilityAction(this, tr("Previous street, counter-clockwise")) { _, _ -> left(); true }
        ViewCompat.addAccessibilityAction(this, tr("Next street, clockwise")) { _, _ -> right(); true }
        ViewCompat.addAccessibilityAction(this, tr("Where am I")) { _, _ -> tap(); true }
        ViewCompat.addAccessibilityAction(this, tr("Nearby points of interest")) { _, _ -> hold(); true }
        ViewCompat.addAccessibilityAction(this, tr("Save this spot to Favorites")) { _, _ -> doubleTap(); true }
        ViewCompat.addAccessibilityAction(this, tr("Report a problem here")) { _, _ -> report(); true }
        // For the point of interest you're on in a list: its hours, calling it, its website.
        ViewCompat.addAccessibilityAction(this, tr("Opening hours of this place")) { _, _ -> detail("hours"); true }
        ViewCompat.addAccessibilityAction(this, tr("Call this place")) { _, _ -> detail("call"); true }
        ViewCompat.addAccessibilityAction(this, tr("Open this place's website")) { _, _ -> detail("website"); true }
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        // Android 14's "request touch passthrough", called by name so it works with any SDK version.
        if (Build.VERSION.SDK_INT >= 34) runCatching {
            AccessibilityNodeInfo::class.java.getMethod("setRequestTouchPassthrough", Boolean::class.javaPrimitiveType).invoke(info, true)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> twoFingers = false
            MotionEvent.ACTION_POINTER_DOWN -> if (event.pointerCount == 2) { twoFingers = true; twoStartY = (event.getY(0) + event.getY(1)) / 2 }
            MotionEvent.ACTION_POINTER_UP -> if (twoFingers && event.pointerCount == 2) {
                val y = (event.getY(0) + event.getY(1)) / 2
                if (twoStartY - y > 80) upWithPlaces()
            }
        }
        return detector.onTouchEvent(event)
    }

    // Tell the map gestures service where this area is, whenever it's on screen and in front,
    // and take it away the moment it isn't, so the screen reader never loses part of the screen.
    private val spot = Rect()
    private fun placeOnScreen() {
        if (isAttachedToWindow && isShown && hasWindowFocus() && width > 0 && height > 0) {
            val xy = IntArray(2); getLocationOnScreen(xy)
            spot.set(xy[0], xy[1], xy[0] + width, xy[1] + height)
            MapGesturesService.setPad(Rect(spot))
        } else MapGesturesService.setPad(null)
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(changed, l, t, r, b); placeOnScreen() }
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) { super.onWindowFocusChanged(hasWindowFocus); placeOnScreen() }
    override fun onVisibilityChanged(changedView: View, visibility: Int) { super.onVisibilityChanged(changedView, visibility); placeOnScreen() }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); post { placeOnScreen() } }
    override fun onDetachedFromWindow() { MapGesturesService.setPad(null); super.onDetachedFromWindow() }
}

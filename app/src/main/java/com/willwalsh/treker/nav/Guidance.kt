package com.willwalsh.treker.nav

import com.willwalsh.treker.tr

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import com.willwalsh.treker.TrekerApp
import com.willwalsh.treker.Units
import com.willwalsh.treker.data.Geo
import com.willwalsh.treker.data.LatLon
import com.willwalsh.treker.data.Place
import com.willwalsh.treker.data.StreetArea
import com.willwalsh.treker.location.Fix
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class TravelMode(val label: String) { WARMER(tr("Getting warmer")), PEDESTRIAN(tr("Pedestrian")), MOTORIZED(tr("Motorized")), TRANSIT(tr("Public transit")) }

/**
 * Follows you along a route and decides what to say, the way HumanWare's GPS does:
 * - in a vehicle: "In 2 miles, turn left onto Main Street." and again at 1 mile; at 0.2 miles
 *   "Get ready to turn left onto Main Street."; at the turn "Turn left onto Main Street.";
 * - walking: "In 200 feet, ..." then "Get ready to ..." at about 100 feet, then the instruction about 5 seconds
 *   before the intersection (at least 50 feet), so it's finished before you reach the corner;
 * - once the turn has actually been made: "Continue for 2.3 miles. Then, turn right onto Oak Avenue."
 * Tells [onOffRoute] when you've clearly left the route or are going the wrong way along it.
 */
class RouteFollower(
    val route: Route,
    private val walking: Boolean,
    private val units: Units,
    private val say: (String) -> Unit,
    private val show: (String) -> Unit,
    private val onOffRoute: () -> Unit,
    private val onArrive: () -> Unit,
    /** Where you're really going (the building or place itself), to tell which side of the road it's on. */
    private val destination: LatLon? = null,
    /** Whether street names are announced while guiding: the street you've just turned onto, as the route names it. */
    private val streetOn: () -> Boolean = { false },
    /** Tells live exploration you're now on this street; true when it's a different street from before. */
    private val onStreet: (String) -> Boolean = { false },
) {
    private val pts = route.points
    /** Cumulative distance along the route at each point. */
    private val along: DoubleArray = DoubleArray(pts.size).also { a ->
        for (i in 1 until pts.size) a[i] = a[i - 1] + Geo.distance(pts[i - 1], pts[i])
    }
    private val total = if (along.isEmpty()) 0.0 else along.last()
    private var next = 1
    private var seg = 0
    private var proj = 0.0
    private var offCount = 0
    private var offSince = 0L
    private var wrongWayCount = 0
    private var arrived = false
    /** The instruction for the next maneuver has been said at the turn; waiting for you to make it. */
    private var turnSaid = false
    private var readySaid = false
    private val headsUpSaid = HashSet<Double>()
    /** How far the next maneuver was when the previous one was completed: heads-ups longer than this are skipped. */
    private var legLength = 0.0

    /** Live numbers for the Active route screen. */
    var remainingMeters = total
        private set
    var toNextMeters = 0.0
        private set

    private val metric = units == Units.METERS
    /** Heads-up distances: 2 miles and 1 mile driving (3 and 1.5 km), 200 feet walking (60 m). */
    private val headsUps: List<Double> = when {
        walking -> listOf(60.0)
        metric -> listOf(3000.0, 1500.0)
        else -> listOf(3218.7, 1609.3)
    }
    /** "Get ready to ..." distance: 0.2 miles driving (300 m), about 100 feet walking (30 m). */
    private val getReady = when { walking -> 30.0; metric -> 300.0; else -> 321.9 }

    init { legLength = maneuverAt(1) }

    private fun maneuverAt(i: Int): Double = route.maneuvers.getOrNull(i)?.let { along[it.shapeIndex.coerceIn(0, pts.size - 1)] } ?: total

    private fun isDestination(m: Maneuver) = m.type in 4..6

    /** Which side the destination is on, from the route: "on the right", "on the left", or null. */
    val destinationSide: String? = destination?.let { sideAtEnd(pts, it) }
        ?: route.maneuvers.lastOrNull()?.let { when (it.type) { 5 -> tr("on the right"); 6 -> tr("on the left"); else -> null } }

    /** The street of the stretch you're on now, and its other names, like US 59 for Southwest Freeway. */
    fun currentStreets(): List<String> = route.maneuvers.getOrNull((next - 1).coerceAtLeast(0))?.let { m -> (listOf(m.street) + m.otherStreets).filter { it.isNotBlank() } }.orEmpty()

    companion object {
        /**
         * Which side the destination is on as you arrive: the direction of the last 20 meters of the route,
         * and where the destination is from the end of the route. Null when it's straight ahead or right on the road.
         */
        fun sideAtEnd(pts: List<LatLon>, dest: LatLon): String? {
            if (pts.size < 2) return null
            val end = pts.last()
            var back = 0.0; var i = pts.size - 1
            while (i > 0 && back < 20) { back += Geo.distance(pts[i - 1], pts[i]); i-- }
            val start = pts[i]
            if (Geo.distance(start, end) < 3) return null
            return sideOf(Geo.bearing(start, end), end, dest)
        }

        /** "on the right" or "on the left" of someone at [from] going [travel], or "straight ahead", or null. */
        fun sideOf(travel: Double, from: LatLon, dest: LatLon): String? {
            if (Geo.distance(from, dest) < 2.5) return null
            val diff = Geo.angleDiff(travel, Geo.bearing(from, dest))
            return when {
                diff in 20.0..160.0 -> tr("on the right")
                diff in -160.0..-20.0 -> tr("on the left")
                Math.abs(diff) < 20 && Geo.distance(from, dest) > 5 -> tr("straight ahead")
                else -> null
            }
        }
    }

    /**
     * The instruction in words, always in the same shape: "Turn left onto Oak Avenue.",
     * "Go straight onto Main Street.", "Keep right onto ...", "Arrive at your destination, on the right."
     */
    private fun words(m: Maneuver): String {
        if (isDestination(m)) return tr("Arrive at your destination") + (destinationSide?.let { ", $it" } ?: "") + "."
        val s = m.street.trim()
        val verb = when (m.type) {
            9 -> tr("Turn slightly right"); 10 -> tr("Turn right"); 11 -> tr("Turn sharp right")
            16 -> tr("Turn slightly left"); 15 -> tr("Turn left"); 14 -> tr("Turn sharp left")
            8, 17, 22 -> tr("Go straight")
            23 -> tr("Keep right"); 24 -> tr("Keep left")
            18 -> tr("Take the ramp on the right"); 19 -> tr("Take the ramp on the left")
            20 -> if (m.exitNumber.isNotBlank()) tr("Take exit %1\$s on the right", m.exitNumber) else tr("Take the exit on the right")
            21 -> if (m.exitNumber.isNotBlank()) tr("Take exit %1\$s on the left", m.exitNumber) else tr("Take the exit on the left")
            25 -> tr("Merge")
            else -> null
        }
        // A highway exit also says where it goes, from its signs: "Take exit 3 on the right toward NH 16, Portsmouth."
        if (verb != null && m.exitToward.isNotBlank() && m.type in 18..21)
            return if (s.isNotEmpty()) tr("%1\$s onto %2\$s, toward %3\$s.", verb, s, m.exitToward) else tr("%1\$s toward %2\$s.", verb, m.exitToward)
        if (verb != null && s.isNotEmpty()) return tr("%1\$s onto %2\$s.", verb, s)
        return m.text.trim().let { if (it.endsWith(".")) it else "$it." }
    }

    /** "Continue for 0.4 miles. Then, turn left onto Oak Avenue." for the stretch you're on now. */
    fun continueWords(): String {
        val nm = route.maneuvers.getOrNull(next) ?: return ""
        return tr("Continue for %1\$s. Then, %2\$s", Geo.distanceWords((maneuverAt(next) - proj).coerceAtLeast(0.0), units), lowerFirst(words(nm)))
    }

    /** The first instruction, said when guidance starts. */
    fun firstInstruction(): String = route.maneuvers.firstOrNull()?.let { words(it) } ?: ""

    /** "In 0.3 miles, turn left onto Main Street." for Where am I and Repeat instruction. */
    fun nextInstructionWords(): String {
        val m = route.maneuvers.getOrNull(next) ?: return ""
        return tr("In %1\$s, %2\$s", Geo.distanceWords(toNextMeters, units), lowerFirst(words(m)))
    }

    /** Every instruction still to come, with how far away it is, for Step-by-step directions. */
    fun remainingSteps(): List<String> = route.maneuvers.withIndex().drop(next).map { (i, m) ->
        "${Geo.distanceWords((maneuverAt(i) - proj).coerceAtLeast(0.0), units)}: ${words(m)}"
    }

    fun onFix(f: Fix) {
        if (arrived || pts.size < 2) return
        // Where along the route are you? Look near where you were last time.
        var bestD = Double.MAX_VALUE; var bestSeg = seg
        val from = (seg - 5).coerceAtLeast(0); val to = (seg + 80).coerceAtMost(pts.size - 2)
        for (i in from..to) {
            val d = StreetArea.distanceToSegment(f.pos, pts[i], pts[i + 1])
            if (d < bestD) { bestD = d; bestSeg = i }
        }
        // Lost track (a GPS jump or a long gap): look along the whole route.
        if (bestD > 40) for (i in 0 until pts.size - 1) {
            val d = StreetArea.distanceToSegment(f.pos, pts[i], pts[i + 1])
            if (d < bestD - 5) { bestD = d; bestSeg = i }
        }
        seg = bestSeg
        proj = along[seg] + StreetArea.projectT(f.pos, pts[seg], pts[seg + 1]) * (along[seg + 1] - along[seg])
        remainingMeters = (total - proj).coerceAtLeast(0.0)

        // Off the route: clearly away from it for a while. In a vehicle, a highway's frontage road or express
        // lanes run 30 to 80 meters from the main lanes, and GPS can put you on the wrong one for a few seconds:
        // still heading the way the route goes, you're only off it when you're well away (100 meters) or stay
        // away for 15 seconds; heading another way, after 45 meters for 4 seconds.
        val clock = System.currentTimeMillis()
        val course0 = f.course
        val parallel = !walking && course0 != null && Math.abs(Geo.angleDiff(course0, Geo.bearing(pts[bestSeg], pts[bestSeg + 1]))).let { minOf(it, 180 - it) } < 25
        val offLimit = if (walking) 20.0 + f.accuracy.coerceAtMost(20f) else 35.0 + f.accuracy.coerceAtMost(25f)
        if (bestD > offLimit) {
            if (offSince == 0L) offSince = clock
            offCount++
            val away = clock - offSince
            val gone = when {
                walking -> offCount >= 3
                parallel -> bestD > 100 || (offCount >= 6 && away >= 15_000)
                else -> bestD > 80 || (offCount >= 3 && away >= 4_000)
            }
            if (gone) { offCount = 0; offSince = 0L; onOffRoute(); return }
        } else { offCount = 0; offSince = 0L }
        // Going the wrong way along the route, like a missed turn followed by turning around.
        val course = f.course
        if (course != null && f.speed > (if (walking) 0.8f else 3f)) {
            val segBearing = Geo.bearing(pts[seg], pts[seg + 1])
            if (Math.abs(Geo.angleDiff(course, segBearing)) > 120) {
                if (++wrongWayCount >= (if (walking) 6 else 5)) { wrongWayCount = 0; onOffRoute(); return }
            } else wrongWayCount = 0
        }

        // Walking, the end of the route is only reached when you're right at it; Guidance then guides the
        // last few steps to the destination itself.
        if (remainingMeters < (if (walking) 4.0 else 30.0) && Geo.distance(f.pos, pts.last()) < (if (walking) 10.0 else 50.0)) {
            arrived = true; onArrive(); return
        }

        // Turns already behind you (GPS skipped past them): don't announce them late, move on.
        val margin = if (walking) 6.0 else 25.0
        while (!turnSaid && next < route.maneuvers.size - 1 && proj > maneuverAt(next) + margin) { next++; legLength = maneuverAt(next) - proj; continued = false }
        if (!continued && !turnSaid) { continued = true; say(continueWords()) }
        val m = route.maneuvers.getOrNull(next) ?: return
        val mAt = maneuverAt(next)
        val toTurn = mAt - proj
        toNextMeters = toTurn.coerceAtLeast(0.0)

        if (turnSaid) {
            // The instruction was given at the turn; a few meters onto the new street, say what comes next.
            if (proj > mAt + (if (walking) 4.0 else 10.0)) completeManeuver()
            return
        }
        show(nextInstructionWords())
        val speed = f.speed.toDouble()
        // The instruction itself: walking, about 5 seconds before the intersection's center and never less than
        // 15 meters, so with GPS running a second or two behind and the time it takes to say, it's heard before
        // the corner, not in the crosswalk. Driving, about 3 seconds ahead.
        val now = if (walking) maxOf(15.0, speed * 5) else maxOf(30.0, speed * 3)
        when {
            isDestination(m) -> {
                // Arrival is handled above; give the heads-ups and get-ready only.
                if (toTurn <= getReady && !readySaid && legLength > getReady * 1.3) { readySaid = true; say(tr("Get ready to %1\$s", lowerFirst(words(m)))) }
                else headsUp(toTurn, m)
            }
            toTurn <= now -> { turnSaid = true; say(words(m)) }
            toTurn <= getReady && !readySaid && legLength > getReady * 1.3 -> {
                readySaid = true
                say(tr("Get ready to %1\$s", lowerFirst(words(m))))
            }
            else -> headsUp(toTurn, m)
        }
    }

    private fun headsUp(toTurn: Double, m: Maneuver) {
        if (toTurn <= getReady * 1.5) return
        // The nearest heads-up distance you've just come within, if it fits in this stretch of the route.
        val due = headsUps.filter { it !in headsUpSaid && toTurn <= it && legLength > it * 1.15 }
        if (due.isEmpty()) return
        headsUpSaid.addAll(headsUps.filter { it >= toTurn })
        say(tr("In %1\$s, %2\$s", Geo.distanceWords(due.minOrNull()!!, units), lowerFirst(words(m))))
    }

    /** Once a turn is made: always "Continue for X. Then, <next instruction>." */
    private fun completeManeuver() {
        // The street the turn just made puts you on, said straight away with the next instruction:
        // "On Mason Road. Continue for 2.6 miles. Then, ..." The route knows the street the moment you've
        // turned; waiting for GPS to settle on it took 10 seconds or more in a car.
        val onto = route.maneuvers.getOrNull(next)?.street?.takeIf { it.isNotBlank() }
        next++
        turnSaid = false; readySaid = false; headsUpSaid.clear()
        val newStreet = onto != null && onStreet(onto)
        val on = if (newStreet && streetOn()) tr("On %1\$s. ", onto) else ""
        if (route.maneuvers.getOrNull(next) == null) { if (on.isNotEmpty()) say(on.trim()); return }
        val d = (maneuverAt(next) - proj).coerceAtLeast(0.0)
        legLength = d
        toNextMeters = d
        continued = true
        say(on + continueWords())
        show(nextInstructionWords())
    }

    /** "Continue for ..." has been said for the stretch you're on (at the start it's part of the start announcement). */
    private var continued = true

    private fun lowerFirst(s: String) = if (s.length > 1 && s[0].isUpperCase() && !s[1].isUpperCase()) s[0].lowercase() + s.substring(1) else s
}

/**
 * Turn-by-turn guidance, all on the phone. Walking and motorized routes come from Valhalla on the
 * offline map and are recalculated when you leave them. Public transit trips come from
 * Transitous; the walks to and from stops are guided offline, and rides announce your stops.
 */
class Guidance(private val app: TrekerApp, private val scope: CoroutineScope) {
    val active = mutableStateOf(false)
    val mode = mutableStateOf<TravelMode?>(null)
    val destination = mutableStateOf<Place?>(null)
    /** Where the last route ended, for finding the door once guidance has finished. */
    @Volatile var lastArrived: Place? = null
    val current = mutableStateOf("")
    val status = mutableStateOf("")
    val steps = mutableStateListOf<String>()
    /** Live distances for the Active route screen, updated with every GPS fix. */
    val remaining = mutableStateOf(0.0)
    val traveled = mutableStateOf(0.0)
    private var lastTraveledAt: LatLon? = null

    val router by lazy { Router(app) }

    /** A trip from one map into another, waiting for the choice of an online or offline route. */
    class CrossMapQuestion(val fromMap: String, val toMap: String, val answer: kotlinx.coroutines.CompletableDeferred<Boolean>)
    val crossMapQuestion = mutableStateOf<CrossMapQuestion?>(null)
    /** For this trip, if it goes from one map into another: online first (true) or offline first (false). */
    private var tripOnline: Boolean? = null

    /** Online or offline for a trip from one map into another, as set, or asked when the setting says to. */
    private suspend fun chooseCrossMap(from: LatLon, to: LatLon): Boolean? {
        val maps = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { router.mapsCrossed(from, to) }.getOrNull() } ?: return null
        return when (app.settings.crossMapRoutes) {
            com.willwalsh.treker.CrossMapRoutes.ONLINE -> true
            com.willwalsh.treker.CrossMapRoutes.OFFLINE -> false
            com.willwalsh.treker.CrossMapRoutes.ASK -> {
                val q = CrossMapQuestion(maps.first, maps.second, kotlinx.coroutines.CompletableDeferred())
                crossMapQuestion.value = q
                // Started by voice with the screen off, say, nobody may see the question: offline after a minute.
                try {
                    kotlinx.coroutines.withTimeoutOrNull(60_000) { q.answer.await() } ?: false.also {
                        say(tr("No choice made, so the route is made offline."), true)
                    }
                } finally { if (crossMapQuestion.value === q) crossMapQuestion.value = null }
            }
        }
    }
    private var follower: RouteFollower? = null

    /** While guiding: the names of the street the route has you on right now. */
    fun routeStreets(): List<String> = if (active.value) follower?.currentStreets().orEmpty() else emptyList()
    /** Walking or driving a route: the route itself says which street you're on. */
    val followingRoute: Boolean get() = active.value && follower != null && (mode.value == TravelMode.PEDESTRIAN || mode.value == TravelMode.MOTORIZED) && !rerouting
    private var trip: TransitTrip? = null
    private var job: Job? = null
    private var rerouting = false
    /** Fixes guidance follows: real GPS, or made-up ones moving along the route in practice mode. */
    private val fixes = MutableStateFlow<Fix?>(null)
    private var simJob: Job? = null
    private val units get() = app.settings.units

    /** While paused, guidance keeps following you and the screen keeps updating, but nothing is said. */
    private fun say(text: String, interrupt: Boolean = false) {
        com.willwalsh.treker.diag.AppLog.i("Guidance", (if (interrupt) "Say now: " else "Say: ") + text)
        if (app.settings.liveExploration) app.speaker.say(text, interrupt, guide = true) }
    private fun show(text: String) { current.value = text; refreshSteps() }

    private fun refreshSteps() {
        val list = follower?.remainingSteps() ?: trip?.let { t -> t.legs.drop(t.index).map { it.instruction } } ?: emptyList()
        if (list != steps.toList()) { steps.clear(); steps.addAll(list) }
    }

    fun start(place: Place, travel: TravelMode) {
        com.willwalsh.treker.ui.AppNav.doorTarget = null
        stop(silent = true)
        app.location.setLowPower(false)
        val here = app.location.fix.value
        if (here == null) { say(tr("Your location isn't known yet. Wait for GPS and try again."), true); return }
        destination.value = place; mode.value = travel; active.value = true
        current.value = ""; steps.clear()
        traveled.value = 0.0; remaining.value = 0.0; lastTraveledAt = null
        status.value = tr("Getting a %1\$s route to %2\$s.", travel.label.lowercase(), place.name)
        job = scope.launch {
            // Real GPS feeds guidance unless practice mode is moving you along the route.
            launch { app.location.fix.collect { f -> if (simJob == null && f != null) fixes.value = f } }
            try {
                when (travel) {
                    TravelMode.TRANSIT -> startTransit(here.pos, place)
                    TravelMode.WARMER -> startWarmer(here, place)
                    else -> startRoute(here, place, travel == TravelMode.PEDESTRIAN)
                }
            } catch (e: Exception) {
                status.value = e.message ?: tr("Couldn't start guidance.")
                say(status.value, true)
                stop(silent = true)
                return@launch
            }
            fixes.collect { f -> if (f != null && active.value) onFix(f) }
        }
    }

    private suspend fun startRoute(here: Fix, place: Place, walking: Boolean) {
        lastApproachSaid = Double.MAX_VALUE; precisionWarned = false
        noteCourse(here)
        tripOnline = chooseCrossMap(here.pos, place.pos)
        val route = routeAhead(here, place.pos, walking)
        follow(route, walking, onArrive = { if (walking) endOfWalkingRoute() else arrive() }, final = true)
        remaining.value = route.lengthMeters
        status.value = tr("Route length, %1\$s, about %2\$s.", Geo.distanceWords(route.lengthMeters, units), minutes(route.seconds))
        // HumanWare style: "Motorized guidance. To. Corner Cafe. Route length, 4.3 miles. Head north on Main Street."
        say(tr("%1\$s guidance. To. %2\$s. Route length, %3\$s. ", if (walking) tr("Pedestrian") else tr("Motorized"), place.name, Geo.distanceWords(route.lengthMeters, units)) +
            (follower?.let { "${it.firstInstruction()} ${it.continueWords()}" } ?: ""), true)
        follower?.let { current.value = it.firstInstruction() }
        if (app.settings.simulate) simulate(route, walking)
    }

    /** The route ends on the nearest street or path; the destination itself may be a few steps further. */
    private fun endOfWalkingRoute() {
        val dest = destination.value ?: return arrive()
        val f = fixes.value ?: return arrive()
        val d = Geo.distance(f.pos, dest.pos)
        if (d <= app.settings.arrivalDistance.meters) return arrive()
        follower = null
        lastApproachSaid = d; lastApproachTime = System.currentTimeMillis()
        current.value = listOf(dest.name, Geo.distanceWords(d, units), app.explorer.direction(f, dest.pos)).filter { it.isNotBlank() }.joinToString(", ")
        say(tr("End of the route. %1\$s. To find the door, use Camera on the Active route tab.", current.value), true)
    }

    private fun follow(route: Route, walking: Boolean, onArrive: () -> Unit, final: Boolean = lastFinal) {
        lastWalking = walking; lastOnArrive = onArrive; lastFinal = final
        follower = RouteFollower(route, walking, units,
            say = { say(it) }, show = { show(it) },
            onOffRoute = { reroute(walking, onArrive) }, onArrive = onArrive,
            destination = destination.value?.pos.takeIf { final },
            streetOn = { app.settings.isOn(com.willwalsh.treker.LiveItem.STREET, true) },
            onStreet = { app.explorer.takeStreet(it) })
        routeSide = follower?.destinationSide
        refreshSteps()
    }

    private var lastWalking = true
    private var lastRerouteAt = 0L

    /** Whether the route being followed ends at the destination itself (not a transit stop). */
    private var lastFinal = true
    private var lastOnArrive: () -> Unit = {}

    /**
     * A new route from where you are, continuing the way you're going (like mainstream GPS apps), so it
     * doesn't tell you to make U-turns to get back to the old route. [manual] is the Recalculate route button.
     */
    private fun reroute(walking: Boolean, onArrive: () -> Unit, manual: Boolean = false) {
        if (rerouting) return
        // Never more than one automatic recalculation every 15 seconds: if GPS keeps putting you away from
        // every new route (indoors, or a poor fix), you'd otherwise hear Off route. Recalculating. every 2 seconds.
        val now = System.currentTimeMillis()
        if (!manual && now - lastRerouteAt < 15_000) return
        lastRerouteAt = now
        val target = destination.value?.pos ?: follower?.route?.points?.lastOrNull() ?: return
        val f = fixes.value ?: return
        rerouting = true
        say(if (manual) tr("Recalculating.") else tr("Off route. Recalculating."), true)
        status.value = tr("Recalculating.")
        scope.launch {
            try {
                val r = routeAhead(f, target, walking)
                follow(r, walking, onArrive)
                remaining.value = r.lengthMeters
                status.value = tr("Route length, %1\$s, about %2\$s.", Geo.distanceWords(r.lengthMeters, units), minutes(r.seconds))
                val first = follower?.firstInstruction().orEmpty()
                current.value = first
                say(tr("New route. Route length, %1\$s. %2\$s %3\$s", Geo.distanceWords(r.lengthMeters, units), first, follower?.continueWords().orEmpty()))
            } catch (e: Exception) {
                status.value = e.message ?: tr("Couldn't recalculate.")
                say(status.value, true)
            } finally { rerouting = false }
        }
    }

    // The way you were last going, kept for a minute after you stop, so a new route still starts that way.
    private var lastCourse: Double? = null
    private var lastCourseAt = 0L
    private fun noteCourse(f: Fix) {
        val c = f.course
        if (c != null && f.speed > (if (mode.value == TravelMode.PEDESTRIAN) 0.6f else 2f)) { lastCourse = c; lastCourseAt = System.currentTimeMillis() }
    }
    private fun heading(): Double? = lastCourse?.takeIf { System.currentTimeMillis() - lastCourseAt < 60_000 }

    /**
     * A route that starts the way you're already going, like Google Maps or Waze. If Valhalla still
     * wants a U-turn early on, try again from a little further ahead along your way and keep going
     * until the route turns off naturally.
     */
    private suspend fun routeAhead(f: Fix, target: LatLon, walking: Boolean): Route {
        val h = heading()
        // The route starts where the router joined the street network, which can be well away from you
        // (in a building or a car park). It's followed from where you are, so you're on it from the start
        // and not told you're off route straight away.
        fun fromHere(r: Route) = if (Geo.distance(f.pos, r.points.firstOrNull() ?: f.pos) > 10) r.startingFrom(f.pos) else r
        val first = fromHere(router.route(f.pos, target, walking, app.settings, h, preferOnline = tripOnline))
        if (h == null) return first
        val near = if (walking) 150.0 else 3000.0
        if (!first.uTurnWithin(near)) return first
        for (ahead in if (walking) listOf(25.0, 60.0) else listOf(150.0, 400.0, 900.0)) {
            val start = Geo.move(f.pos, h, ahead)
            val r = runCatching { router.route(start, target, walking, app.settings, h, preferOnline = tripOnline) }.getOrNull() ?: continue
            if (!r.uTurnWithin(near)) return r.startingFrom(f.pos)
        }
        return first
    }

    /** The Recalculate route button. */
    fun recalculate() {
        if (!active.value) { app.speaker.say(tr("No guidance running."), true); return }
        if (mode.value == TravelMode.WARMER) { app.speaker.say(tr("Getting warmer has no route to recalculate. %1\$s", current.value), true); return }
        if (trip != null && follower == null) { app.speaker.say(tr("Recalculating isn't available while riding transit."), true); return }
        reroute(lastWalking, lastOnArrive, manual = true)
    }

    private fun onFix(f: Fix) {
        // Distance traveled, from reasonably precise fixes only.
        if (f.accuracy <= 30f) {
            lastTraveledAt?.let { val d = Geo.distance(it, f.pos); if (d in 1.0..300.0) traveled.value += d }
            lastTraveledAt = f.pos
        }
        noteCourse(f)
        noteTrail(f)
        if (mode.value == TravelMode.WARMER) { warmerFix(f); return }
        follower?.onFix(f)
        // The next instruction on screen, with its distance, refreshed with every fix.
        follower?.let { remaining.value = it.remainingMeters; it.nextInstructionWords().ifBlank { null }?.let { w -> current.value = w } }
        if (follower == null) destination.value?.let { remaining.value = Geo.distance(f.pos, it.pos) }
        refreshSteps()
        if (mode.value == TravelMode.PEDESTRIAN && active.value) approach(f)
        trip?.let { onTransitFix(it, f) }
    }

    // ---- Getting warmer: no route, just how far the place is and which way ----

    private var warmerSaid = ""
    private var warmerSaidAt = 0L
    private var warmerSaidDistance = 0.0

    private fun startWarmer(here: Fix, place: Place) {
        lastWalking = true; routeSide = null; follower = null
        val words = warmerWords(here)
        remaining.value = Geo.distance(here.pos, place.pos)
        current.value = words?.let { "$it." } ?: "${Geo.distanceWords(remaining.value, units)}."
        status.value = ""
        warmerSaid = current.value; warmerSaidAt = System.currentTimeMillis(); warmerSaidDistance = remaining.value
        say(tr("Getting warmer guidance. To. %1\$s. %2\$s", place.name, current.value), true)
    }

    /**
     * "20 feet at 6 o'clock", or "20 feet behind you", following the Directions setting. The direction
     * is from the way you're walking, or the way the top of the phone points when you're standing still.
     */
    private fun warmerWords(f: Fix): String? {
        val dest = destination.value ?: return null
        val dist = Geo.distanceWords(Geo.distance(f.pos, dest.pos), units)
        val dir = app.explorer.direction(f, dest.pos)
        return when {
            dir.isBlank() -> dist
            app.settings.directionStyle == com.willwalsh.treker.DirectionStyle.CLOCK -> "$dist at $dir"
            else -> "$dist $dir"
        }
    }

    private fun warmerFix(f: Fix) {
        val dest = destination.value ?: return
        val d = Geo.distance(f.pos, dest.pos)
        remaining.value = d
        if (d <= app.settings.arrivalDistance.meters && f.accuracy <= maxOf(app.settings.gpsAccuracy.meters, app.settings.arrivalDistance.meters.toFloat())) { arrive(); return }
        val words = warmerWords(f) ?: return
        current.value = "$words."
        val now = System.currentTimeMillis()
        // Said when the way or the distance has changed enough, at most every 3 seconds; and every 15 seconds anyway.
        val moved = Math.abs(d - warmerSaidDistance) >= maxOf(3.0, warmerSaidDistance * 0.1)
        val turned = words.substringAfter(Geo.distanceWords(d, units)) != warmerSaid.substringAfter(Geo.distanceWords(warmerSaidDistance, units)).removeSuffix(".")
        if ((now - warmerSaidAt >= 3000 && (moved || turned)) || now - warmerSaidAt >= 15_000) {
            warmerSaid = current.value; warmerSaidAt = now; warmerSaidDistance = d
            say(current.value)
        }
    }

    // ---- The last few steps of a walk: straight to the destination, not just the end of the street ----

    private var lastApproachSaid = Double.MAX_VALUE
    private var lastApproachTime = 0L
    private var precisionWarned = false

    /**
     * Walking within about 150 feet of the destination: BlindExplorer says how far it is and which way,
     * and only says you've arrived once you're within the arrival distance with GPS precise enough
     * to be sure.
     */
    private fun approach(f: Fix) {
        val dest = destination.value ?: return
        val d = Geo.distance(f.pos, dest.pos)
        if (d > 45 && follower != null) return
        val s = app.settings
        val precise = f.accuracy <= maxOf(s.gpsAccuracy.meters, s.arrivalDistance.meters.toFloat())
        if (d <= s.arrivalDistance.meters && precise) { arrive(); return }
        if (!precise) {
            if (!precisionWarned) {
                precisionWarned = true
                say(tr("Within about %1\$s of %2\$s, but GPS isn't precise enough here to say exactly where.", Geo.distanceWords(d + f.accuracy, units), dest.name))
            }
            return
        }
        precisionWarned = false
        val now = System.currentTimeMillis()
        // Speak each time you've closed about a fifth of the remaining distance, at most every 3 seconds.
        if (d < lastApproachSaid * 0.8 && now - lastApproachTime > 3000) {
            lastApproachSaid = d; lastApproachTime = now
            val words = listOf(dest.name, Geo.distanceWords(d, units), app.explorer.direction(f, dest.pos)).filter { it.isNotBlank() }
            current.value = words.joinToString(", ")
            say(current.value, true)
        }
    }

    private var routeSide: String? = null

    /** "You have arrived at your destination, on the left. Route deactivated." */
    private fun arrive() {
        val f = fixes.value
        val dest = destination.value
        lastArrived = dest
        // The side is judged from the way you've really been moving over the last few meters, walking or
        // in a car, and where the destination is from you. If that can't be told, from the route's end.
        val here = f?.pos ?: trail.lastOrNull()
        val moving = travelBearing(if (lastWalking) 6.0 else 20.0)
        val side = (if (here != null && dest != null && moving != null) RouteFollower.sideOf(moving, here, dest.pos) else null) ?: routeSide
        status.value = tr("You have arrived at your destination") + (side?.let { ", $it" } ?: "") + "."
        // Aira or Be My Eyes for the last few feet, walking or driving.
        val help = app.settings.arrivalHelp
        val apps = if (mode.value == TravelMode.TRANSIT) emptyList() else com.willwalsh.treker.help.VisualHelp.offered(app, help)
        val offer = apps.isNotEmpty()
        // Opening by itself only when one app is chosen; Ask each time leaves the choice to you.
        val open = offer && help.pkg != null && app.settings.arrivalHelpOpen
        val extra = when {
            open -> tr(" Opening %1\$s.", help.label)
            apps.size >= 2 -> tr(" For help with the last few feet, say call %1\$s or call %2\$s, or tap either Call button on the Explore tab.", apps[0].label, apps[1].label)
            offer -> tr(" For help with the last few feet, say call %1\$s, or tap Call %2\$s on the Explore tab.", apps[0].label, apps[0].label)
            else -> ""
        }
        say(tr("%1\$s Route deactivated.%2\$s", status.value, extra), true)
        stop(silent = true)
        if (offer) com.willwalsh.treker.help.VisualHelp.arrivedAt.longValue = System.currentTimeMillis()
        if (open) com.willwalsh.treker.help.VisualHelp.open(app, help)
    }

    // The last few dozen meters you've moved, for the direction you were really going.
    private val trail = ArrayDeque<LatLon>()
    private fun noteTrail(f: Fix) {
        if (f.accuracy > 25) return
        val last = trail.lastOrNull()
        if (last == null || Geo.distance(last, f.pos) >= 2) { trail.addLast(f.pos); while (trail.size > 60) trail.removeFirst() }
    }
    private fun travelBearing(min: Double): Double? {
        val cur = trail.lastOrNull() ?: return null
        for (p in trail.reversed()) if (Geo.distance(p, cur) >= min) return Geo.bearing(p, cur)
        return null
    }

    private fun sideOf(f: Fix, p: LatLon): String? {
        val facing = f.course ?: heading() ?: return null
        if (Geo.distance(f.pos, p) < 3) return null
        val diff = Geo.angleDiff(facing, Geo.bearing(f.pos, p))
        return when { diff in 30.0..150.0 -> tr("on the right"); diff in -150.0..-30.0 -> tr("on the left"); else -> null }
    }

    // ---- Public transit ----

    private suspend fun startTransit(from: LatLon, place: Place) {
        val t = Transit.plan(from, place.pos, units, app.settings.transitWalkMinutes) ?: throw Exception(tr("No public transit trip found to %1\$s.", place.name))
        if (t.legs.isEmpty()) throw Exception(tr("No public transit trip found to %1\$s.", place.name))
        trip = t
        status.value = tr("Transit trip to %1\$s: %2\$s", place.name, t.summary)
        say(tr("Public transit guidance. To. %1\$s. %2\$s", place.name, t.summary), true)
        startLeg(t)
    }

    private suspend fun startLeg(t: TransitTrip) {
        val leg = t.legs.getOrNull(t.index) ?: return
        follower = null
        show(leg.instruction)
        say(leg.instruction)
        if (leg.walking) {
            // Walk to the stop with offline walking guidance when the map allows; otherwise straight-line hints.
            val here = fixes.value?.pos ?: leg.from.pos
            runCatching { router.route(here, leg.to.pos, true, app.settings, fixes.value?.course) }.onSuccess { r ->
                follow(r, true, onArrive = { advanceLeg() }, final = false)
                current.value = follower?.firstInstruction().orEmpty()
                if (app.settings.simulate) simulate(r, true)
            }
        }
        refreshSteps()
    }

    private var advancing = false

    /** Moves to the next part of the trip, once, however many GPS fixes ask for it. */
    private fun advanceLeg() {
        if (advancing) return
        advancing = true
        val t = trip ?: return
        t.index++
        scope.launch {
            try { if (t.index >= t.legs.size) arrive() else startLeg(t) } finally { advancing = false }
        }
    }

    private fun onTransitFix(t: TransitTrip, f: Fix) {
        val leg = t.legs.getOrNull(t.index) ?: return
        if (leg.walking) {
            if (follower == null) {
                val d = Geo.distance(f.pos, leg.to.pos)
                current.value = listOf(leg.to.name, Geo.distanceWords(d, units), app.explorer.direction(f, leg.to.pos))
                    .filter { it.isNotBlank() }.joinToString(", ")
                if (d < 20) advanceLeg()
            }
            return
        }
        val fromStart = Geo.distance(f.pos, leg.from.pos)
        if (!leg.boarded && fromStart > 150) {
            leg.boarded = true
            say(tr("Riding the %1\$s. I'll tell you as you pass each stop.", leg.lineName))
        }
        if (!leg.boarded) return
        // Count the stops you've passed.
        while (leg.stopsPassed < leg.between.size && Geo.distance(f.pos, leg.between[leg.stopsPassed].pos) < 60) {
            val s = leg.between[leg.stopsPassed]
            leg.stopsPassed++
            val left = leg.between.size - leg.stopsPassed + 1
            say(if (left == 1) tr("%1\$s. Your stop, %2\$s, is next.", s.name, leg.to.name) else tr("%1\$s. %2\$s stops to go.", s.name, left))
            current.value = tr("%1\$s stops to %2\$s", left, leg.to.name)
        }
        val toEnd = Geo.distance(f.pos, leg.to.pos)
        if (!leg.warned && toEnd < 400) { leg.warned = true; say(tr("Get ready, %1\$s is coming up.", leg.to.name)) }
        if (toEnd < 60 && !advancing) { say(tr("Get off now at %1\$s.", leg.to.name), true); advanceLeg() }
    }

    // ---- Practice mode ----

    private fun simulate(route: Route, walking: Boolean) {
        simJob?.cancel()
        simJob = scope.launch {
            val speed = if (walking) 1.4 else 12.0
            val pts = route.points
            var i = 0
            var pos = pts.first()
            delay(4000)
            while (isActive && i < pts.size - 1) {
                var step = speed
                while (step > 0 && i < pts.size - 1) {
                    val d = Geo.distance(pos, pts[i + 1])
                    if (d <= step) { pos = pts[i + 1]; step -= d; i++ }
                    else { pos = Geo.move(pos, Geo.bearing(pos, pts[i + 1]), step); step = 0.0 }
                }
                val course = if (i < pts.size - 1) Geo.bearing(pos, pts[i + 1]) else null
                fixes.value = Fix(pos, 5f, speed.toFloat(), course, System.currentTimeMillis())
                delay(1000)
            }
        }
    }

    /** Repeat the current instruction. Speaks even while paused, because you asked. */
    fun repeat() {
        val text = follower?.nextInstructionWords()?.ifBlank { null } ?: current.value.ifBlank { status.value }
        app.speaker.say(text.ifBlank { tr("No guidance running.") }, true)
    }

    /**
     * Where am I during guidance, HumanWare style:
     * "On route. To. Corner Cafe. Traveled: 1.2 miles. Remaining: 3.4 miles. Next intersection in 250 feet.
     * 3 ways, Main Street crossing Oak Avenue. In 0.3 miles, turn left onto Oak Avenue."
     */
    suspend fun whereAmIOnRoute(): String {
        val level = app.settings.whereAmIVerbosity
        if (mode.value == TravelMode.WARMER) {
            val f = app.location.fix.value
            val parts = arrayListOf(tr("Getting warmer."))
            destination.value?.let { parts.add(tr("To. %1\$s.", it.name)) }
            if (f != null) warmerWords(f)?.let { parts.add("$it.") }
            if (f != null && level == com.willwalsh.treker.Verbosity.DETAILED) parts.addAll(app.explorer.placeWords(f, withCity = true, details = true))
            if (f != null) app.explorer.gpsWords(f, level)?.let { parts.add(it) }
            return parts.joinToString(" ")
        }
        val parts = ArrayList<String>()
        parts.add(tr("On route."))
        destination.value?.let { parts.add(tr("To. %1\$s.", it.name)) }
        if (level != com.willwalsh.treker.Verbosity.BRIEF) parts.add(tr("Traveled: %1\$s.", Geo.distanceWords(traveled.value, units)))
        parts.add(tr("Remaining: %1\$s.", Geo.distanceWords(remaining.value, units)))
        val f = app.location.fix.value
        if (f != null && level == com.willwalsh.treker.Verbosity.DETAILED) parts.addAll(app.explorer.placeWords(f, withCity = true, details = true))
        if (f != null && level != com.willwalsh.treker.Verbosity.BRIEF) app.explorer.nextIntersectionWords(f)?.let { parts.add(it) }
        val nextWords = follower?.nextInstructionWords()?.ifBlank { null } ?: current.value.ifBlank { null }
        nextWords?.let { parts.add(it.trim().let { w -> if (w.endsWith(".")) w else "$w." }) }
        if (f != null) app.explorer.gpsWords(f, level)?.let { parts.add(it) }
        return parts.joinToString(" ")
    }

    fun stop(silent: Boolean = false) {
        val wasActive = active.value
        active.value = false
        job?.cancel(); job = null
        simJob?.cancel(); simJob = null
        follower = null; trip = null; tripOnline = null
        crossMapQuestion.value = null
        if (wasActive && !silent) app.speaker.say(tr("Guidance stopped."), true)
    }

    private fun minutes(s: Double): String {
        val m = (s / 60).toInt().coerceAtLeast(1)
        return if (m >= 60) tr("%1\$s hours %2\$s minutes", m / 60, m % 60) else tr("%1\$s minutes", m)
    }
}

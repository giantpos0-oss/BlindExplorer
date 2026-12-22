package com.willwalsh.treker.explore

import com.willwalsh.treker.tr

import com.willwalsh.treker.TrekerApp
import com.willwalsh.treker.data.Geo
import com.willwalsh.treker.location.Fix
import kotlinx.coroutines.launch

/**
 * A sound and the favorite's name when you come within about 10 meters of one of your favorites, with no
 * beacon or guidance needed. Each favorite alerts once, then again only after you've been at least
 * 30 meters away, so standing at home doesn't keep alerting. Quiet while paused, with a poor GPS fix,
 * and for the place guidance or the beacon is already taking you to (they announce arriving themselves).
 */
class FavoriteAlerts(private val app: TrekerApp) {
    /** Favorites you're near now: alerted, and not alerted again until you've moved away. */
    private val near = HashSet<String>()

    fun onFix(f: Fix) {
        if (!app.settings.nearFavoriteAlert || !app.settings.liveExploration) return
        if (f.accuracy > 20f) return
        val heading = app.guidance.destination.value?.pos
        val beaconTo = app.beacon.target.value?.pos
        for (p in app.favorites.items.toList()) {
            val key = "${p.name}|${p.pos.lat}|${p.pos.lon}"
            val d = Geo.distance(f.pos, p.pos)
            if (d > 30) { near.remove(key); continue }
            if (d > 10 || key in near) continue
            near.add(key)
            if ((heading != null && Geo.distance(heading, p.pos) < 5) || (beaconTo != null && Geo.distance(beaconTo, p.pos) < 5)) continue
            com.willwalsh.treker.diag.AppLog.i("Favorites", "Near ${p.name}")
            app.scope.launch {
                app.beacon.arrivalTune()
                app.speaker.say(tr("Near %1\$s, %2\$s.", p.name, Geo.distanceWords(d, app.settings.units)), false)
            }
        }
    }
}

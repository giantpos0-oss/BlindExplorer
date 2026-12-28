package com.willwalsh.treker.explore

import com.willwalsh.treker.tr

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.willwalsh.treker.MainActivity
import com.willwalsh.treker.TrekerApp
import com.willwalsh.treker.location.ShakeDetector
import kotlinx.coroutines.launch

/**
 * Keeps GPS and live exploration running when the screen is off or you're in another app.
 * Android requires a notification while it runs.
 */
class ExploreService : LifecycleService() {

    override fun onCreate() {
        super.onCreate()
        instance = this
        val app = application as TrekerApp
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Live exploration", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, ExploreService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val pause = PendingIntent.getService(this, 2, Intent(this, ExploreService::class.java).setAction(ACTION_PAUSE), PendingIntent.FLAG_IMMUTABLE)
        val n: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle(tr("Blind Explorer is running"))
            .setContentText(tr("Tap to go into the app or use the notification actions for more options."))
            .setStyle(NotificationCompat.BigTextStyle().bigText(tr("Blind Explorer is running. Tap to go into the app or use the notification actions for more options.")))
            .setContentIntent(open)
            .addAction(0, tr("Pause or resume"), pause)
            .addAction(0, tr("Stop BlindExplorer"), stop)
            .setOngoing(true)
            .build()
        notification = n
        runCatching { ServiceCompat.startForeground(this, 7, n, types(app)) }.onFailure { stopSelf(); return }
        // Voice control was on when BlindExplorer was last closed: listen again.
        if (app.settings.voiceControl && app.voice.hasMicPermission) app.voice.start(announce = false)
        app.location.start()
        lifecycleScope.launch { app.location.fix.collect { f -> if (f != null) { app.explorer.onFix(f); app.favoriteAlerts.onFix(f) } } }
        // Shake the phone to hear where you are, even with the screen off or in another app.
        shake = ShakeDetector(this, { app.settings.shakeStrength.g },
            onShake = {
                // Paused means quiet: a phone jostled in a pocket or bag while paused mustn't start talking.
                if (!app.settings.liveExploration) com.willwalsh.treker.diag.AppLog.i("Explore", "Shake ignored: paused")
                else com.willwalsh.treker.diag.AppLog.i("Explore", "Shake")
                if (app.settings.liveExploration && app.settings.shakeWhereAmI) {
                    if (app.settings.vibrate) app.speaker.tick(60)
                    lifecycleScope.launch { app.speaker.say(app.explorer.whereAmI(), interrupt = true) }
                }
            },
            onMotion = { lastMotion = System.currentTimeMillis(); app.location.setLowPower(false) },
        ).also { it.start() }
        // Save battery while you're still: after 2 minutes without moving (and not being guided or using
        // What's Around wand), GPS drops to a low-power check every 15 seconds until the phone moves again.
        lifecycleScope.launch {
            var anchor: com.willwalsh.treker.data.LatLon? = null
            var stillSince = System.currentTimeMillis()
            while (true) {
                kotlinx.coroutines.delay(10_000)
                val f = app.location.fix.value ?: continue
                val now = System.currentTimeMillis()
                val a = anchor
                if (a == null || com.willwalsh.treker.data.Geo.distance(a, f.pos) > 15 || f.speed > 0.7f || now - lastMotion < 15_000) {
                    anchor = f.pos; stillSince = now
                }
                val busy = app.guidance.active.value || app.whatsAround.running.value
                app.location.setLowPower(!busy && now - stillSince > 120_000)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val app = application as TrekerApp
        when (intent?.action) {
            ACTION_PAUSE -> { app.togglePause(); return START_STICKY }
        }
        if (intent?.action == ACTION_STOP) { shutDown(); return START_NOT_STICKY }
        return START_STICKY
    }

    /** Closing BlindExplorer from the recent apps list stops it completely, the same as Stop BlindExplorer. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        shutDown()
        super.onTaskRemoved(rootIntent)
    }

    private fun shutDown() {
        com.willwalsh.treker.diag.AppLog.i("App", "Stopped from the notification or recent apps")
        val app = application as TrekerApp
        app.whatsAround.stop()
        app.guidance.stop(silent = true)
        app.speaker.stop()
        app.location.stop()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
        // Close BlindExplorer completely, so it starts fresh next time: Explore tab, nothing remembered
        // about where you were in the app, and the startup announcement. A moment's pause lets settings save.
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, 400)
    }

    private var shake: ShakeDetector? = null
    @Volatile private var lastMotion = System.currentTimeMillis()

    override fun onDestroy() {
        instance = null
        shake?.stop()
        (application as TrekerApp).location.stop()
        (application as TrekerApp).explorer.steps.stop()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "explore"
        private const val ACTION_STOP = "stop"

        /** Closes BlindExplorer completely, as Stop in the notification does. */
        fun quit(context: Context) {
            context.startService(Intent(context, ExploreService::class.java).setAction(ACTION_STOP))
        }
        private const val ACTION_PAUSE = "pause"

        private var instance: ExploreService? = null
        private var notification: Notification? = null

        /** Location always; the microphone too while voice control is on. */
        private fun types(app: TrekerApp): Int {
            if (Build.VERSION.SDK_INT < 29) return 0
            var t = ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            if (Build.VERSION.SDK_INT >= 30 && app.settings.voiceControl && app.voice.hasMicPermission) t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            return t
        }

        /** Voice control turned on or off: tell Android whether BlindExplorer uses the microphone. */
        fun refreshForeground(app: TrekerApp) {
            val s = instance ?: return
            val n = notification ?: return
            runCatching { ServiceCompat.startForeground(s, 7, n, types(app)) }
        }

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, ExploreService::class.java)) }
        }
    }
}

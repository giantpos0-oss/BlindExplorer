package com.willwalsh.treker.help

import com.willwalsh.treker.tr

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.mutableLongStateOf
import androidx.core.app.NotificationCompat
import com.willwalsh.treker.ArrivalHelp

/**
 * Aira and Be My Eyes: a sighted person on a video call, for the last few feet to the door.
 * BlindExplorer opens the app; you start the call there. Neither app lets other apps start a call.
 */
object VisualHelp {
    private const val CHANNEL = "arrival_help"

    /** When guidance last said you'd arrived; the Call button stays on the Explore tab for 10 minutes. */
    val arrivedAt = mutableLongStateOf(0L)
    fun recentlyArrived() = System.currentTimeMillis() - arrivedAt.longValue < 10 * 60_000

    /** Whether BlindExplorer is on screen, so it may open another app. */
    @Volatile var onScreen = false

    fun installed(ctx: Context, h: ArrivalHelp): Boolean =
        h.pkg != null && ctx.packageManager.getLaunchIntentForPackage(h.pkg) != null

    fun installedApps(ctx: Context) = ArrivalHelp.entries.filter { installed(ctx, it) }

    /** The apps to offer for a setting: with Ask each time, every one installed; otherwise the one chosen, if installed. */
    fun offered(ctx: Context, h: ArrivalHelp): List<ArrivalHelp> = when (h) {
        ArrivalHelp.OFF -> emptyList()
        ArrivalHelp.ASK -> installedApps(ctx)
        else -> listOf(h).filter { installed(ctx, it) }
    }

    /**
     * Opens the app. When BlindExplorer isn't on screen, Android may not allow that, so a notification
     * is posted too: tap it to open the app.
     */
    fun open(ctx: Context, h: ArrivalHelp): Boolean {
        val launch = h.pkg?.let { ctx.packageManager.getLaunchIntentForPackage(it) } ?: return false
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val started = runCatching { ctx.startActivity(launch) }.isSuccess
        if (!onScreen) notify(ctx, h, launch)
        return started
    }

    private fun notify(ctx: Context, h: ArrivalHelp, launch: Intent) {
        runCatching {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, tr("Call for help at arrival"), NotificationManager.IMPORTANCE_HIGH))
            val pi = PendingIntent.getActivity(ctx, 41, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            nm.notify(41, NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_call)
                .setContentTitle(tr("Call %1\$s", h.label))
                .setContentText(tr("Tap to open %1\$s for help with the last few feet.", h.label))
                .setContentIntent(pi).setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build())
        }
    }
}

package com.willwalsh.treker.data

import com.willwalsh.treker.tr

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.willwalsh.treker.TrekerApp
import java.util.concurrent.TimeUnit

/**
 * Map updates, in the background: every six hours BlindExplorer checks for newer builds of the maps you
 * have, even when it's closed. On Wi-Fi, with Update maps automatically on, it downloads them; otherwise,
 * and in any case once they're done, a notification says so. Tap it for Offline maps.
 */
object MapUpdates {
    const val EXTRA_OPEN_MAPS = "open_offline_maps"
    private const val CHANNEL = "map_updates"
    private const val NOTE_READY = 51
    private const val NOTE_WORKING = 52

    fun schedule(context: Context) {
        val req = PeriodicWorkRequestBuilder<MapUpdateCheck>(6, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("map-updates", ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    private fun channel(context: Context): NotificationManager {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Map updates", NotificationManager.IMPORTANCE_DEFAULT))
        return nm
    }

    private fun openMaps(context: Context): PendingIntent {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)!!
            .putExtra(EXTRA_OPEN_MAPS, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(context, 51, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    fun notify(context: Context, title: String, text: String) {
        channel(context).notify(NOTE_READY, NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openMaps(context)).setAutoCancel(true).build())
    }

    fun working(context: Context, text: String): ForegroundInfo {
        val n = NotificationCompat.Builder(channelContext(context), CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(tr("Updating maps")).setContentText(text).setOngoing(true).setSilent(true)
            .setContentIntent(openMaps(context)).build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(NOTE_WORKING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(NOTE_WORKING, n)
    }

    private fun channelContext(context: Context): Context { channel(context); return context }

    /** Checks, and downloads on Wi-Fi when allowed. [foreground] lets a long download keep running. */
    suspend fun check(context: Context, foreground: (suspend (String) -> Unit)? = null) {
        val app = context.applicationContext as TrekerApp
        val newer = runCatching { Regions.loadCatalog() }.getOrDefault(emptyList()).filter { Regions.hasUpdate(it) }
        if (newer.isEmpty()) return
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val unmetered = cm?.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
        val names = newer.joinToString(", ") { it.name }
        if (!unmetered || !app.settings.autoUpdateMaps) {
            notify(context, tr("Map update ready: %1\$s", names),
                tr("Newer maps are ready: %1\$s. Tap to update them in Offline maps", names) + if (!unmetered) tr(", ideally on Wi-Fi.") else ".")
            return
        }
        val done = ArrayList<String>()
        val failed = ArrayList<String>()
        for (r in newer) {
            foreground?.invoke(tr("Updating the %1\$s map.", r.name))
            runCatching { Regions.download(r) }.onSuccess { done.add(r.name); com.willwalsh.treker.diag.AppLog.i("Maps", "Updated ${r.name}") }.onFailure { failed.add(r.name); com.willwalsh.treker.diag.AppLog.e("Maps", "Update failed: ${r.name}", it) }
        }
        if (done.isNotEmpty()) notify(context, tr("Maps updated: %1\$s", done.joinToString(", ")),
            tr("Updated: %1\$s.", done.joinToString(", ")) + if (failed.isNotEmpty()) tr(" Didn't update: %1\$s; tap to try in Offline maps.", failed.joinToString(", ")) else "")
        else if (failed.isNotEmpty()) notify(context, tr("Map update didn't finish"), tr("Didn't update: %1\$s. Tap to try in Offline maps.", failed.joinToString(", ")))
    }
}

class MapUpdateCheck(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        runCatching { MapUpdates.check(applicationContext) { text -> runCatching { setForeground(MapUpdates.working(applicationContext, text)) } } }
        return Result.success()
    }
}

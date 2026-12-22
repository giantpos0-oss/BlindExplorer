package com.willwalsh.treker.backup

import com.willwalsh.treker.tr

import android.content.Context
import android.net.Uri
import com.willwalsh.treker.BuildConfig
import com.willwalsh.treker.data.Offline
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Backs up and restores BlindExplorer: favorites, settings, map reports and fixes, and if you choose,
 * the offline maps, all in one .zip file you keep wherever you like (your phone, Google Drive, a
 * computer). Without maps it's one plain JSON file, like SandFly's; with maps, which are too big for that,
 * it's a .zip holding the same JSON and the map files. Restoring adds the backup's favorites to the ones you have, and replaces settings, and maps
 * if the backup has them.
 */
object Backup {
    /** Settings kept in a backup. Not: what the updater and ducking keep for themselves. */
    private val PREFS = listOf("settings", "favorites", "corrections", "reports")

    fun mapFiles(): List<File> =
        Offline.mapsDir.listFiles { f -> f.isFile && (f.name.endsWith(".db") || f.name.endsWith(".tar")) }?.sortedBy { it.name } ?: emptyList()

    fun mapsSize(): Long = mapFiles().sumOf { it.length() }

    /** Everything but the maps, as one JSON object. */
    private fun settingsJson(ctx: Context, withMaps: Boolean): JSONObject {
        val root = JSONObject().put("app", "BlindExplorer").put("version", BuildConfig.VERSION_NAME)
            .put("created", System.currentTimeMillis()).put("maps", withMaps)
        val prefs = JSONObject()
        for (name in PREFS) {
            val o = JSONObject()
            for ((k, v) in ctx.getSharedPreferences(name, Context.MODE_PRIVATE).all) {
                val e = JSONObject()
                when (v) {
                    is Boolean -> e.put("t", "b").put("v", v)
                    is Int -> e.put("t", "i").put("v", v)
                    is Long -> e.put("t", "l").put("v", v)
                    is Float -> e.put("t", "f").put("v", v.toDouble())
                    is String -> e.put("t", "s").put("v", v)
                    is Set<*> -> e.put("t", "ss").put("v", JSONArray(v.map { it.toString() }))
                    else -> continue
                }
                o.put(k, e)
            }
            prefs.put(name, o)
        }
        return root.put("prefs", prefs)
    }

    private fun favoritesCount(ctx: Context) =
        runCatching { JSONArray(ctx.getSharedPreferences("favorites", Context.MODE_PRIVATE).getString("list", "[]")).length() }.getOrDefault(0)

    /** The file name to suggest: .json without maps, .zip with them. */
    fun fileName(date: String, withMaps: Boolean) = tr("BlindExplorer backup %1\$s", date) + if (withMaps) ".zip" else ".json"

    /** Writes the backup to [to]. [progress] gets plain words as it goes. Returns a summary. */
    fun export(ctx: Context, to: Uri, withMaps: Boolean, progress: (String) -> Unit): String {
        val out = ctx.contentResolver.openOutputStream(to, "w") ?: throw IllegalStateException(tr("couldn't open that file"))
        if (!withMaps) {
            out.use { it.write(settingsJson(ctx, false).toString(2).toByteArray()) }
            return tr("Backed up %1\$s favorites and your settings.", favoritesCount(ctx))
        }
        val favorites = favoritesCount(ctx)
        ZipOutputStream(out.buffered(1 shl 16)).use { zip ->
            zip.setLevel(Deflater.BEST_SPEED)
            zip.putNextEntry(ZipEntry("backup.json")); zip.write(settingsJson(ctx, true).toString(2).toByteArray()); zip.closeEntry()
            if (withMaps) {
                val files = mapFiles()
                val total = files.sumOf { it.length() }.coerceAtLeast(1)
                var done = 0L
                var shown = -1
                val buf = ByteArray(1 shl 16)
                for (f in files) {
                    zip.putNextEntry(ZipEntry("maps/${f.name}"))
                    f.inputStream().use { input ->
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            zip.write(buf, 0, n); done += n
                            val pct = (done * 100 / total).toInt()
                            if (pct != shown) { shown = pct; progress(tr("Backing up maps: %1\$s percent.", pct)) }
                        }
                    }
                    zip.closeEntry()
                }
            }
        }
        return tr("Backed up %1\$s favorites and your settings", favorites) + (if (withMaps) tr(", with %1\$s maps.", mapFiles().size / 2) else ".")
    }

    /** Puts saved settings back; favorites are added to yours. Returns how many favorites were added. */
    private fun restorePrefs(ctx: Context, all: JSONObject): Int {
        var added = 0
        for (name in PREFS) {
            val o = all.optJSONObject(name) ?: continue
            val prefs = ctx.getSharedPreferences(name, Context.MODE_PRIVATE)
            if (name == "favorites") {
                val mine = JSONArray(prefs.getString("list", "[]"))
                val theirs = JSONArray(o.optJSONObject("list")?.optString("v") ?: "[]")
                val have = (0 until mine.length()).map { mine.getJSONObject(it) }
                for (i in 0 until theirs.length()) {
                    val f = theirs.getJSONObject(i)
                    val dup = have.any { h -> h.optString("name") == f.optString("name") &&
                        Math.abs(h.optDouble("lat") - f.optDouble("lat")) < 0.00005 && Math.abs(h.optDouble("lon") - f.optDouble("lon")) < 0.00005 }
                    if (!dup) { mine.put(f); added++ }
                }
                prefs.edit().putString("list", mine.toString()).commit()
                continue
            }
            val ed = prefs.edit().clear()
            for (k in o.keys()) {
                val v = o.getJSONObject(k)
                when (v.optString("t")) {
                    "b" -> ed.putBoolean(k, v.getBoolean("v"))
                    "i" -> ed.putInt(k, v.getInt("v"))
                    "l" -> ed.putLong(k, v.getLong("v"))
                    "f" -> ed.putFloat(k, v.getDouble("v").toFloat())
                    "s" -> ed.putString(k, v.getString("v"))
                    "ss" -> ed.putStringSet(k, v.getJSONArray("v").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() })
                }
            }
            ed.commit()
        }
        return added
    }

    /** Reads a backup from [from]. Returns a summary; BlindExplorer then needs to start again. */
    fun import(ctx: Context, from: Uri, progress: (String) -> Unit): String {
        val input = (ctx.contentResolver.openInputStream(from) ?: throw IllegalStateException(tr("couldn't open that file"))).buffered(1 shl 16)
        // A plain JSON backup starts with "{"; a backup with maps is a zip.
        input.mark(4)
        val first = input.read()
        input.reset()
        if (first == '{'.code) {
            val o = JSONObject(input.use { it.readBytes().decodeToString() })
            if (o.optString("app") != "BlindExplorer") throw IllegalStateException("that isn't a BlindExplorer backup")
            val added = restorePrefs(ctx, o.optJSONObject("prefs") ?: JSONObject())
            return tr("Restored your settings and added %1\$s favorites.", added)
        }
        var sawAbout = false
        var addedFavorites = 0
        var maps = 0
        val staged = ArrayList<Pair<File, File>>()
        ZipInputStream(input.buffered(1 shl 16)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                when {
                    e.name == "backup.json" -> {
                        val o = JSONObject(zip.readBytes().decodeToString())
                        if (o.optString("app") != "BlindExplorer") throw IllegalStateException("that isn't a BlindExplorer backup")
                        sawAbout = true
                        o.optJSONObject("prefs")?.let { addedFavorites += restorePrefs(ctx, it) }
                    }
                    e.name.startsWith("maps/") && !e.isDirectory -> {
                        val name = File(e.name).name
                        if (!(name.endsWith(".db") || name.endsWith(".tar"))) continue
                        val part = File(Offline.mapsDir, "$name.restore")
                        progress(tr("Restoring map %1\$s.", name))
                        part.outputStream().use { zip.copyTo(it, 1 shl 16) }
                        staged.add(part to File(Offline.mapsDir, name))
                        if (name.endsWith(".db")) maps++
                    }
                }
            }
        }
        if (!sawAbout) { staged.forEach { it.first.delete() }; throw IllegalStateException(tr("that isn't a BlindExplorer backup")) }
        // Only once the whole backup has been read do restored maps replace the ones here.
        if (staged.isNotEmpty()) {
            Offline.installed.map { it.id }.forEach { Offline.close(it) }
            for ((part, dest) in staged) { dest.delete(); part.renameTo(dest) }
        }
        return tr("Restored your settings, added %1\$s favorites", addedFavorites) + (if (maps > 0) tr(", and restored %1\$s maps.", maps) else ".")
    }
}

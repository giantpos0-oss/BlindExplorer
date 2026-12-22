package com.willwalsh.treker.ui

import com.willwalsh.treker.tr

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.willwalsh.treker.TrekerApp
import com.willwalsh.treker.backup.Backup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Back up favorites, settings and, if wanted, maps to a file; restore them from one. */
@Composable
fun BackupSection() {
    val app = LocalContext.current.applicationContext as TrekerApp
    val scope = rememberCoroutineScope()
    val status = remember { mutableStateOf("") }
    val busy = remember { mutableStateOf(false) }
    val withMaps = remember { mutableStateOf(false) }
    val restoreFrom = remember { mutableStateOf<android.net.Uri?>(null) }
    val mapsSize = remember { Backup.mapsSize() }

    fun run(work: suspend () -> String, after: (() -> Unit)? = null) {
        busy.value = true
        scope.launch {
            val msg = runCatching { withContext(Dispatchers.IO) { work() } }.getOrElse { tr("That didn't work: %1\$s.", it.message ?: "unknown problem") }
            status.value = msg; busy.value = false
            app.speaker.say(msg, true)
            after?.invoke()
        }
    }

    val onSaved: (android.net.Uri?) -> Unit = { uri ->
        if (uri != null) {
            status.value = tr("Backing up.")
            run({ Backup.export(app, uri, withMaps.value) { status.value = it } })
        }
    }
    val saveJson = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json"), onSaved)
    val saveZip = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip"), onSaved)
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) restoreFrom.value = uri }

    Column {
        Text(tr("Save your favorites, settings, and map reports and fixes in one file, kept wherever you choose: on your phone, ") +
            tr("in Google Drive or another app. Restore it on this phone or a new one."), fontSize = 16.sp)
        SwitchRow(tr("Include offline maps, %1\$s", sizeWords(mapsSize)), withMaps.value) { withMaps.value = it }
        Text(if (withMaps.value) "With maps, the backup is a large .zip file and takes a while; maps can also simply be downloaded again."
            else "The backup is one small .json file.", fontSize = 15.sp)
        BigButton(if (busy.value) tr("Working…") else tr("Back up to a file")) {
            if (!busy.value) {
                val name = Backup.fileName(SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()), withMaps.value)
                if (withMaps.value) saveZip.launch(name) else saveJson.launch(name)
            }
        }
        BigButton("Restore from a backup file") { if (!busy.value) open.launch(arrayOf("application/json", "application/zip", "application/octet-stream", "text/plain", "*/*")) }
        if (status.value.isNotBlank()) Text(status.value, fontSize = 17.sp,
            modifier = Modifier.padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite })
    }

    restoreFrom.value?.let { uri ->
        AlertDialog(
            onDismissRequest = { restoreFrom.value = null },
            title = { Text(tr("Restore this backup?")) },
            text = { Text(tr("Its favorites are added to yours. Your settings, and maps if it has them, are replaced. ") +
                tr("BlindExplorer then closes; open it again to use what was restored."), fontSize = 16.sp) },
            confirmButton = { TextButton(onClick = {
                restoreFrom.value = null
                status.value = tr("Restoring.")
                run({ Backup.import(app, uri) { status.value = it } + tr(" BlindExplorer will now close. Open it again.") }) {
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        com.willwalsh.treker.explore.ExploreService.quit(app)
                    }, 5000)
                }
            }) { Text(tr("Restore")) } },
            dismissButton = { TextButton(onClick = { restoreFrom.value = null }) { Text(tr("Cancel")) } },
        )
    }
}

private fun sizeWords(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> "%.1f gigabytes".format(bytes / 1e9)
    bytes >= 1_000_000 -> "${bytes / 1_000_000} megabytes"
    else -> tr("none downloaded")
}

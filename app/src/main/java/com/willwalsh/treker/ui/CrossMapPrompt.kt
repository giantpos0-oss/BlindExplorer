package com.willwalsh.treker.ui

import com.willwalsh.treker.tr

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import com.willwalsh.treker.TrekerApp

/**
 * Starting a route from one map into another, with Routes from one map into another set to Ask each time:
 * online (most accurate) or offline (no internet needed). Closing it without choosing means offline.
 */
@Composable
fun CrossMapPrompt() {
    val app = LocalContext.current.applicationContext as TrekerApp
    val q = app.guidance.crossMapQuestion.value ?: return
    fun answer(online: Boolean) {
        app.guidance.crossMapQuestion.value = null
        q.answer.complete(online)
    }
    AlertDialog(
        onDismissRequest = { answer(false) },
        title = { Text(tr("Route across two maps"), modifier = Modifier.semantics { heading() }) },
        text = {
            Text(tr("This trip goes from the %1\$s map into the %2\$s map. An online route is the most accurate. An offline route needs no internet; it joins the two maps where a road crosses between them.", q.fromMap, q.toMap), fontSize = 18.sp)
        },
        confirmButton = { TextButton(onClick = { answer(true) }) { Text(tr("Online"), fontSize = 18.sp) } },
        dismissButton = { TextButton(onClick = { answer(false) }) { Text(tr("Offline"), fontSize = 18.sp) } },
    )
}

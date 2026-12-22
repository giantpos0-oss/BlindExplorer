package com.willwalsh.treker.ui

import com.willwalsh.treker.tr

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.willwalsh.treker.TrekerApp
import com.willwalsh.treker.glasses.MetaGlasses

/** Settings and help, Meta glasses (Play Store version). */
@Composable
fun GlassesSection() {
    val context = LocalContext.current
    val app = context.applicationContext as TrekerApp
    val status by MetaGlasses.status.collectAsState()
    val linked by MetaGlasses.linked.collectAsState()
    val activity = context as? Activity
    // Meta's toolkit talks to the glasses over Bluetooth, which needs permission first.
    val askBluetooth = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) activity?.let { MetaGlasses.connect(it) }
        else app.speaker.say(tr("BlindExplorer needs permission to use Bluetooth to connect to your glasses."), true)
    }
    Column {
        Heading(tr("Meta glasses"))
        Text(tr("Status: %1\$s", status), fontSize = 18.sp)
        if (!linked) {
            BigButton(tr("Connect Meta glasses")) {
                val needs = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
                if (needs) askBluetooth.launch(Manifest.permission.BLUETOOTH_CONNECT)
                else activity?.let { MetaGlasses.connect(it) }
            }
        } else {
            MetaGlasses.MicrophoneButton()
            BigButton(tr("Disconnect Meta glasses")) { activity?.let { MetaGlasses.disconnect(it) } }
        }
        Text(tr("With Ray-Ban Meta, Oakley Meta or Meta Ray-Ban Display glasses: ") +
            tr("BlindExplorer's voice already plays through your glasses like any Bluetooth headset. ") +
            tr("Connect Meta glasses opens the Meta AI app to connect BlindExplorer, so your glasses' capture button works in BlindExplorer: ") +
            tr("press it for Where am I, or on a route, where you are on it; press and hold it to give a voice command; ") +
            tr("press it twice to repeat the last direction on a route, or otherwise pause or resume. ") +
            tr("You can also say Hey Meta, start BlindExplorer. ") +
            tr("For voice control with no hands at all, choose Allow voice control through your glasses: BlindExplorer then listens through your glasses' microphone, using the glasses' own speech recognition. Say wake up, then what you want, then go to sleep, the same as voice control on the phone. ") +
            tr("This is a test feature, and needs the Meta AI app with your glasses paired, and Android 12 or newer."),
            fontSize = 16.sp)
    }
}

package com.willwalsh.treker.ui

import com.willwalsh.treker.tr

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.willwalsh.treker.TrekerApp
import com.willwalsh.treker.voice.CommandRunner
import com.willwalsh.treker.voice.VoiceControl

/** The Voice control switch, asking for the microphone the first time. Used on the Explore tab and in settings. */
@Composable
fun VoiceControlSwitch() {
    val app = LocalContext.current.applicationContext as TrekerApp
    val v = app.voice
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) v.start() else app.speaker.say(tr("Voice control needs the microphone. You can allow it in your phone's settings for BlindExplorer."), true)
    }
    val choosing = remember { mutableStateOf(false) }
    fun go() { if (v.hasMicPermission) v.start() else ask.launch(Manifest.permission.RECORD_AUDIO) }
    SwitchRow(tr("Voice control"), v.state.value != VoiceControl.State.OFF) { on ->
        if (!on) v.stop()
        else if (!app.settings.recognizerChosen) choosing.value = true
        else go()
    }
    // The first time: which speech recognition to download.
    if (choosing.value) {
        var pick by remember { mutableStateOf(app.settings.recognizer) }
        AlertDialog(
            onDismissRequest = { choosing.value = false },
            title = { Text(tr("Choose speech recognition")) },
            text = {
                Column(Modifier.selectableGroup()) {
                    Text(tr("Voice control downloads what it needs now. You can change this later in Settings and help, Voice control."), fontSize = 16.sp)
                    for (e in com.willwalsh.treker.SpeechEngine.entries) {
                        Row(Modifier.fillMaxWidth().selectable(selected = pick == e, role = Role.RadioButton) { pick = e }.padding(vertical = 8.dp)) {
                            RadioButton(selected = pick == e, onClick = null)
                            Column(Modifier.padding(start = 8.dp)) {
                                Text(e.label, fontSize = 18.sp)
                                Text(e.about, fontSize = 15.sp)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosing.value = false; v.setEngine(pick); go() }) { Text(tr("Continue")) } },
            dismissButton = { TextButton(onClick = { choosing.value = false }) { Text(tr("Cancel")) } },
        )
    }
}

@Composable
fun VoiceControlSection() {
    val app = LocalContext.current.applicationContext as TrekerApp
    val v = app.voice
    Column {
        VoiceControlSwitch()
        Text(v.status.value, fontSize = 17.sp, modifier = Modifier.padding(vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite })
        if (v.modelStatus.value.isNotBlank()) Text(v.modelStatus.value, fontSize = 16.sp)
        if (v.heard.value.isNotBlank()) Text(tr("Last heard: %1\$s", v.heard.value), fontSize = 16.sp)
        val s = app.settings
        Choices(tr("Speech recognition"), com.willwalsh.treker.SpeechEngine.entries.map { it to it.label }, s.recognizer) { v.setEngine(it) }
        Text(s.recognizer.about, fontSize = 16.sp)
        if (s.recognizer != com.willwalsh.treker.SpeechEngine.PARAKEET && v.parakeetDownloaded)
            BigButton(tr("Delete Parakeet, freeing about 700 megabytes")) { v.deleteParakeet() }
        Choices(tr("Microphone"), com.willwalsh.treker.VoiceMic.entries.map { it to it.label }, s.voiceMic) {
            s.voiceMic = it
            v.restartMic()
        }
        if (s.voiceMic == com.willwalsh.treker.VoiceMic.HEADSET) {
            val mics = remember(v.micInUse.value) { v.bluetoothMics() }
            val options = listOf("" to tr("Any that's connected")) + (mics + listOfNotNull(s.voiceMicDevice.ifBlank { null })).distinct().map { it to it }
            Choices(tr("Bluetooth microphone"), options, s.voiceMicDevice) {
                s.voiceMicDevice = it
                v.restartMic()
            }
            Text(tr("Choose your glasses or earbuds here so voice control never uses another Bluetooth microphone, like your car's, which hears everyone in the car. When the one you chose isn't connected, voice control listens through the phone."), fontSize = 16.sp)
        }
        if (v.micInUse.value.isNotBlank() && v.state.value != VoiceControl.State.OFF) Text(tr("Listening through %1\$s.", v.micInUse.value), fontSize = 16.sp)
        Text(tr("With A headset's, when one is connected, voice control listens through your headset's microphone whenever one is connected: wired, USB or Bluetooth, Meta glasses included, so you don't have to talk to your phone. It switches by itself when you connect or disconnect one. A Bluetooth headset has to go into call mode for its microphone, so while voice control is on, its sound may be a little lower in quality. Choose The phone's own to keep listening through the phone."), fontSize = 16.sp)
        Choices(tr("Pause before I stop listening"), com.willwalsh.treker.ListenPause.entries.map { it to it.label }, s.listenPause) { s.listenPause = it }
        Text(tr("How long a pause means you've finished speaking. Choose Long or Very long if you speak slowly, stutter, or need time to think. If you stop in the middle, like directions to the, BlindExplorer waits for the rest."), fontSize = 16.sp)
        Text(tr("Say wake up, wait for the two rising beeps, then say what you want. You can keep giving commands; say go to sleep when you're done. After two quiet minutes it goes back to sleep by itself. Say stop listening to turn voice control off."), fontSize = 16.sp,
            modifier = Modifier.padding(vertical = 8.dp))
        Heading(tr("What you can say"))
        Text(CommandRunner.HELP, fontSize = 16.sp)
    }
}

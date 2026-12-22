package com.willwalsh.treker.glasses

import com.willwalsh.treker.tr

import android.app.Activity
import android.content.Intent
import com.willwalsh.treker.TrekerApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Meta glasses, GitHub version: not available. Meta's Wearables toolkit is closed source and needs
 * the Meta AI app, so only the Play Store version includes it.
 */
object MetaGlasses {
    const val SUPPORTED = false
    val status: StateFlow<String> = MutableStateFlow(tr("Meta glasses support is only in the Play Store version."))
    val linked: StateFlow<Boolean> = MutableStateFlow(false)
    fun init(app: TrekerApp) {}
    fun connect(activity: Activity) {}
    fun disconnect(activity: Activity) {}
    fun onIntent(intent: Intent?) {}
    @androidx.compose.runtime.Composable fun MicrophoneButton() {}
}

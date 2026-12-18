package com.willwalsh.treker.glasses

import android.app.Activity
import android.content.Intent
import android.os.Build
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.selectors.AutoDeviceSelector
import com.meta.wearable.dat.core.session.DeviceSessionState
import com.meta.wearable.dat.core.types.RegistrationState
import com.meta.wearable.dat.core.voiceinvocations.isVoiceInvocationsIntent
import com.meta.wearable.dat.core.voiceinvocations.startVoiceInvocationsStream
import com.meta.wearable.dat.core.voiceinvocations.types.actions.LaunchApp
import com.meta.wearable.dat.inputs.addInputs
import com.meta.wearable.dat.inputs.types.CapturePressType
import com.meta.wearable.dat.inputs.types.InputEvent
import com.meta.wearable.dat.inputs.types.InputsConfiguration
import com.willwalsh.treker.TrekerApp
import com.willwalsh.treker.diag.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Meta AI glasses (Ray-Ban Meta, Oakley Meta, Meta Ray-Ban Display), through Meta's Wearables Device
 * Access Toolkit. Play Store version only.
 *
 * Once BlindExplorer is connected in the Meta AI app, it opens a session with the glasses whenever
 * they're connected to the phone, and listens to the capture button:
 * - a short press: Where am I (on a route, where you are on it)
 * - press and hold: listen for a voice command
 * - a double press: repeat the last direction, or pause and resume
 * "Hey Meta, start BlindExplorer" brings BlindExplorer forward and says where you are.
 *
 * BlindExplorer's speech already plays through the glasses like any Bluetooth headset; none of
 * this is needed for that. Every event is logged, so Send logs shows what a pair of glasses sends.
 */
object MetaGlasses {
    const val SUPPORTED = true
    private val _status = MutableStateFlow("Not connected.")
    val status: StateFlow<String> = _status
    private val _linked = MutableStateFlow(false)
    /** BlindExplorer is connected in the Meta AI app. */
    val linked: StateFlow<Boolean> = _linked

    private lateinit var app: TrekerApp
    private var started = false

    /** Meta's toolkit needs Android 12 or newer. */
    private val canRun get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    private fun log(msg: String) = AppLog.i("Glasses", msg)

    fun init(app: TrekerApp) {
        this.app = app
        if (!canRun) { _status.value = "Meta glasses need Android 12 or newer."; return }
        val ok = runCatching {
            Wearables.initialize(app).onFailure { error, _ -> log("Couldn't start Meta's toolkit: ${error.description}") }
        }.onFailure { AppLog.e("Glasses", "Toolkit failed to start", it) }.isSuccess
        if (!ok) { _status.value = "Meta glasses support couldn't start."; return }
        started = true
        watchRegistration()
        runSessions()
        listenForHeyMeta()
    }

    private fun watchRegistration() = app.scope.launch {
        Wearables.registrationState.collect { state ->
            log("Registration: $state")
            _linked.value = state == RegistrationState.REGISTERED
            _status.value = when (state) {
                RegistrationState.REGISTERED -> "Connected in Meta AI. Waiting for your glasses."
                RegistrationState.REGISTERING -> "Finishing in the Meta AI app."
                RegistrationState.AVAILABLE -> "Not connected."
                else -> "The Meta AI app isn't available. Install it and pair your glasses first."
            }
        }
    }

    /** One session while BlindExplorer is connected and glasses are with the phone; a new one each time they come back. */
    private fun runSessions() = app.scope.launch {
        combine(Wearables.registrationState, Wearables.devices) { reg, devices -> reg == RegistrationState.REGISTERED && devices.isNotEmpty() }
            .collectLatest { ready ->
                if (!ready) return@collectLatest
                while (true) {
                    runOneSession()
                    delay(5_000)   // the session ended; try again while the glasses are still around
                }
            }
    }

    private suspend fun runOneSession() {
        val created = Wearables.createSession(AutoDeviceSelector())
        val session = created.getOrNull() ?: run {
            log("Couldn't open a session: ${created.errorOrNull()?.description}")
            return
        }
        var said = false
        try {
            kotlinx.coroutines.coroutineScope {
                launch { session.errors.collect { log("Session error: ${it.description}") } }
                launch {
                    session.state.collect { state ->
                        log("Session: $state")
                        if (state == DeviceSessionState.STARTED && !said) {
                            said = true
                            attachButtons(session)
                        }
                        if (state == DeviceSessionState.STOPPED) throw CancellationException("stopped")
                    }
                }
                session.start()
                awaitCancellation()
            }
        } catch (_: CancellationException) {
        } finally {
            runCatching { session.stop() }
            if (said) {
                _status.value = if (_linked.value) "Connected in Meta AI. Waiting for your glasses." else "Not connected."
                app.speaker.say("Meta glasses disconnected.", false)
            }
        }
    }

    private fun kotlinx.coroutines.CoroutineScope.attachButtons(session: com.meta.wearable.dat.core.session.DeviceSession) {
        session.addInputs(InputsConfiguration(consumeBack = false))
            .onSuccess { inputs ->
                _status.value = "Glasses ready. Press the capture button for Where am I."
                app.speaker.say("Meta glasses connected.", false)
                launch { inputs.state.collect { log("Buttons: $it") } }
                launch { inputs.errors.collect { e -> if (e != null) log("Buttons error: ${e.description}") } }
                launch { inputs.events.collect(::onEvent) }
            }
            .onFailure { error, _ ->
                log("Couldn't listen to the buttons: ${error.description}")
                _status.value = "Glasses connected, but their buttons aren't available to BlindExplorer yet."
            }
    }

    private fun onEvent(event: InputEvent) {
        log("Input: $event")
        if (event !is InputEvent.Capture) return
        when (event.pressType) {
            CapturePressType.SHORT_PRESS -> GlassesActions.press(app)
            CapturePressType.HOLD -> GlassesActions.hold(app)
            CapturePressType.DOUBLE_PRESS -> GlassesActions.doublePress(app)
            else -> Unit
        }
    }

    /** "Hey Meta, start BlindExplorer". Meta AI opens BlindExplorer; this answers it and says where you are. */
    private fun listenForHeyMeta() = app.scope.launch {
        Wearables.registrationState.collectLatest { state ->
            if (state != RegistrationState.REGISTERED) return@collectLatest
            while (true) {
                val stream = runCatching { Wearables.startVoiceInvocationsStream(AutoDeviceSelector()) }
                    .onFailure { AppLog.e("Glasses", "Hey Meta couldn't start", it) }.getOrNull() ?: return@collectLatest
                try {
                    kotlinx.coroutines.coroutineScope {
                        launch { stream.state.collect { log("Hey Meta: $it") } }
                        launch {
                            stream.invocations.collect { invocation ->
                                when (invocation) {
                                    is LaunchApp -> {
                                        if (!invocation.responseHandle.sendSuccess(null)) log("Hey Meta: the answer didn't reach Meta AI")
                                        GlassesActions.voiceLaunch(app)
                                    }
                                    else -> log("Hey Meta: $invocation")
                                }
                            }
                        }
                        // A dropped channel is reported here; open it again.
                        stream.errors.collect { e -> log("Hey Meta error: $e"); throw CancellationException("dropped") }
                    }
                } catch (_: CancellationException) {
                } finally {
                    runCatching { stream.close() }
                }
                delay(10_000)
            }
        }
    }

    /** Connect BlindExplorer in the Meta AI app. Opens Meta AI, which comes back here. */
    fun connect(activity: Activity) {
        if (!started) { app.speaker.say(_status.value, true); return }
        log("Connecting in Meta AI")
        runCatching { Wearables.startRegistration(activity) }
            .onFailure { AppLog.e("Glasses", "Couldn't open Meta AI", it); app.speaker.say("Couldn't open the Meta AI app. Is it installed?", true) }
    }

    fun disconnect(activity: Activity) {
        if (!started) return
        log("Disconnecting in Meta AI")
        runCatching { Wearables.startUnregistration(activity) }.onFailure { AppLog.e("Glasses", "Couldn't disconnect", it) }
    }

    /** Opened by Meta AI: either back from connecting, or "Hey Meta, start BlindExplorer" (answered by [listenForHeyMeta]). */
    fun onIntent(intent: Intent?) {
        if (!started || intent == null) return
        if (runCatching { isVoiceInvocationsIntent(intent) }.getOrDefault(false)) log("Opened by Hey Meta")
    }
}

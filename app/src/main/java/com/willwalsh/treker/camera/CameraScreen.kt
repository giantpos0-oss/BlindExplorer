package com.willwalsh.treker.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.willwalsh.treker.TrekerApp
import com.willwalsh.treker.ocr.ImageTensors
import com.willwalsh.treker.ocr.OcrEngine
import com.willwalsh.treker.ui.BigButton
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.roundToInt

enum class CameraMode(val label: String, val help: String) {
    CROSSWALK("Crosswalk",
        "Stand at the curb. Hold the phone upright at chest height, screen toward you, and tip it down a little so the camera sees the crosswalk. " +
            "BlindExplorer says which way and how many degrees to turn so you face along the crosswalk. Keep checking while you cross."),
    DOOR("Find the door",
        "Point the camera at doors, walls and signs and turn slowly. BlindExplorer reads house numbers and signs it sees, and says when it finds " +
            "your destination's number or name, and which way it is."),
    LIGHTS("Traffic lights",
        "Point the camera across the street toward the corner. BlindExplorer says when it sees a traffic light and which way. " +
            "It doesn't tell what color the light is: always cross using your own judgement, the sound of traffic, and the walk signal."),
}

/** The Camera screen: crosswalk alignment, finding the door, and spotting traffic lights. */
@Composable
fun CameraScreen(initial: CameraMode) {
    val context = LocalContext.current
    val app = context.applicationContext as TrekerApp
    var mode by remember { mutableStateOf(initial) }
    var allowed by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    // After "Don't allow" twice, Android stops asking: then the button opens BlindExplorer's app settings.
    var blocked by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        allowed = ok
        val activity = context as? android.app.Activity
        if (!ok && activity != null && !activity.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) blocked = true
    }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }
    // Back from the app settings with the camera allowed.
    val lifecycle = LocalLifecycleOwner.current
    DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME && !allowed &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) allowed = true
        }
        lifecycle.lifecycle.addObserver(obs)
        onDispose { lifecycle.lifecycle.removeObserver(obs) }
    }
    val status = remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        for (m in CameraMode.entries) {
            androidx.compose.foundation.layout.Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .selectable(selected = mode == m, role = Role.RadioButton) { mode = m; app.speaker.say(m.label, true) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = mode == m, onClick = null)
                Text(m.label, fontSize = 18.sp, modifier = Modifier.padding(start = 12.dp))
            }
        }
        Text(mode.help, fontSize = 16.sp, modifier = Modifier.padding(vertical = 8.dp))
        Text(status.value, fontSize = 18.sp, modifier = Modifier.padding(vertical = 8.dp))
        if (!allowed && blocked) {
            Text("The camera is turned off for BlindExplorer. Open app settings, choose Permissions, then Camera, and choose Allow.", fontSize = 16.sp)
            BigButton("Open app settings") {
                runCatching {
                    context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:${context.packageName}")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
        } else if (!allowed) BigButton("Allow the camera") { ask.launch(Manifest.permission.CAMERA) }
    }
    if (allowed) CameraRunner(mode, status)
}

@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
@Composable
private fun CameraRunner(mode: CameraMode, status: androidx.compose.runtime.MutableState<String>) {
    val context = LocalContext.current
    val app = context.applicationContext as TrekerApp
    val owner = LocalLifecycleOwner.current
    val view = LocalView.current
    val brain = remember { Brain(context, app) }
    brain.mode = mode
    brain.status = status

    DisposableEffect(Unit) {
        view.keepScreenOn = true
        val sensors = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val gravity = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                // Smooth it a little, so walking doesn't shake the answer about.
                for (i in 0..2) brain.up[i] = brain.up[i] * 0.8f + e.values[i] * 0.2f
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        gravity?.let { sensors.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME) }

        val executor = Executors.newSingleThreadExecutor()
        val future = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        // Leaving the Camera screen quickly, before the camera is ready, must not turn it on afterwards.
        var disposed = false
        future.addListener({
            if (disposed) return@addListener
            val p = runCatching { future.get() }.getOrElse { status.value = "The camera couldn't start."; return@addListener }
            provider = p
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
            analysis.setAnalyzer(executor) { proxy ->
                val raw = try { proxy.toBitmap() } catch (e: Exception) { proxy.close(); return@setAnalyzer }
                val degrees = proxy.imageInfo.rotationDegrees
                proxy.close()
                val frame = ImageTensors.rotate(raw, degrees)
                if (frame !== raw) raw.recycle()
                runCatching { brain.onFrame(frame) }
                frame.recycle()
            }
            runCatching {
                p.unbindAll()
                val cam = p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, analysis)
                // Focal length in pixels across the short side of the sensor, which is the upright picture's width.
                val info = Camera2CameraInfo.from(cam.cameraInfo)
                val mm = info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
                val sensor = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                if (mm != null && sensor != null) brain.focalPerWidth = (mm / minOf(sensor.width, sensor.height)).toDouble()
            }.onFailure { status.value = "The camera couldn't start." }
        }, ContextCompat.getMainExecutor(context))

        onDispose {
            disposed = true
            view.keepScreenOn = false
            sensors.unregisterListener(listener)
            runCatching { provider?.unbindAll() }
            executor.execute { brain.close() }
            executor.shutdown()
        }
    }
}

/** What happens to each camera picture, by mode, and what's said about it. */
private class Brain(context: Context, private val app: TrekerApp) {
    @Volatile var mode = CameraMode.CROSSWALK
    var status: androidx.compose.runtime.MutableState<String>? = null
    val up = floatArrayOf(0f, 9.8f, 0f)
    /** Focal length divided by the picture's width; about 0.95 on most phones' main camera. */
    @Volatile var focalPerWidth = 0.95

    private val ctx = context.applicationContext
    private var lights: LightDetector? = null
    private var ocr: OcrEngine? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    private fun show(text: String) { main.post { status?.value = text } }
    private fun say(text: String, beep: Boolean = false) { if (beep) app.speaker.beep(); app.speaker.say(text, true); show(text) }

    fun onFrame(frame: Bitmap) {
        when (mode) {
            CameraMode.CROSSWALK -> crosswalk(frame)
            CameraMode.LIGHTS -> lights(frame)
            CameraMode.DOOR -> door(frame)
        }
    }

    /** Which way something at [x] in the picture is: "ahead", "slightly left", "to the right". */
    private fun direction(x: Float, width: Int): String {
        val deg = Math.toDegrees(atan((x - width / 2.0) / (focalPerWidth * width)))
        return when {
            abs(deg) < 6 -> "ahead"
            abs(deg) < 18 -> if (deg < 0) "slightly left" else "slightly right"
            else -> if (deg < 0) "to the left" else "to the right"
        }
    }

    // ------------------------------------------------------------ crosswalk

    private val veers = ArrayDeque<Double>()
    private var lastSpoken = 0L
    private var lastFound = 0L
    private var lostSaid = true
    private var tipSaid = 0L

    private fun crosswalk(frame: Bitmap) {
        val now = System.currentTimeMillis()
        when (val r = Crosswalk.measure(frame, up, focalPerWidth * frame.width)) {
            is Crosswalk.Result.TipDown -> if (now - tipSaid > 4000) { tipSaid = now; say("Tip the phone down toward the crosswalk.") }
            is Crosswalk.Result.NotFound -> {
                if (!lostSaid && now - lastFound > 2000) { lostSaid = true; veers.clear(); say("No crosswalk in view.") }
                else if (lostSaid) show("No crosswalk in view.")
            }
            is Crosswalk.Result.Found -> {
                lastFound = now
                veers.addLast(r.reading.veer); while (veers.size > 5) veers.removeFirst()
                val v = veers.sorted()[veers.size / 2]
                val words = if (abs(v) < 4) "Straight." else "Turn ${if (v < 0) "left" else "right"} ${abs(v).roundToInt()} degrees."
                if (lostSaid || now - lastSpoken > 1500) {
                    lastSpoken = now
                    say(if (lostSaid) "Crosswalk. $words" else words, beep = lostSaid)
                    lostSaid = false
                } else show(words)
            }
        }
    }

    // ------------------------------------------------------------ traffic lights

    private val seen = ArrayDeque<Boolean>()
    private var lightSaidAt = 0L
    private var lightGoneAt = 0L
    private var lightShowing = false

    private fun lights(frame: Bitmap) {
        val d = lights ?: LightDetector(ctx).also { lights = it }
        val boxes = d.find(frame)
        val now = System.currentTimeMillis()
        seen.addLast(boxes.isNotEmpty()); while (seen.size > 3) seen.removeFirst()
        // Only believe it when it's in two of the last three pictures.
        val present = seen.count { it } >= 2
        if (present && boxes.isNotEmpty()) {
            val where = direction(boxes.first().cx, frame.width)
            val n = boxes.size
            val words = if (n > 1) "$n traffic lights, nearest $where." else "Traffic light, $where."
            if (!lightShowing || now - lightSaidAt > 8000) { lightSaidAt = now; say(words, beep = !lightShowing) } else show(words)
            lightShowing = true; lightGoneAt = now
        } else if (lightShowing && now - lightGoneAt > 3000) {
            lightShowing = false; show("No traffic light in view.")
        } else if (!lightShowing) show("No traffic light in view.")
    }

    // ------------------------------------------------------------ finding the door

    private var lastRead = 0L
    private val recent = HashMap<String, Long>()
    private var foundSaidAt = 0L

    private fun door(frame: Bitmap) {
        val now = System.currentTimeMillis()
        if (now - lastRead < 700) return
        lastRead = now
        val engine = ocr ?: OcrEngine(ctx, OcrEngine.Model.TINY).also { ocr = it }
        val result = engine.read(frame, limit = 960, orient = false, adaptive = false, retryBlurry = false, correct = false, secondCrop = false)
        val lines = result.lines.filter { it.confidence > 0.6f && it.text.isNotBlank() }
        if (lines.isEmpty()) { show("No writing in view."); return }

        val dest = app.guidance.destination.value
        val number = dest?.let { houseNumber(it.address) ?: houseNumber(it.name) }
        val nameWords = dest?.name?.takeIf { houseNumber(it) == null }?.let { words(it) }.orEmpty()

        // Your destination's number or name: said every couple of seconds while it's in view.
        val match = lines.firstOrNull { l -> number != null && Regex("\\b${Regex.escape(number)}\\b", RegexOption.IGNORE_CASE).containsMatchIn(l.text) }
            ?: lines.firstOrNull { l -> nameWords.isNotEmpty() && words(l.text).count { it in nameWords } * 2 >= nameWords.size.coerceAtLeast(1) }
        if (match != null) {
            if (now - foundSaidAt > 2000) {
                foundSaidAt = now
                val what = if (number != null && match.text.contains(number, true)) number else dest?.name ?: match.text
                say("$what found, ${direction(match.box.cx, frame.width)}.", beep = true)
            }
            return
        }
        // Otherwise read what's there that hasn't just been said: numbers first, then the biggest writing.
        recent.entries.removeAll { now - it.value > 10_000 }
        val fresh = lines.filter { recent[it.text.lowercase()] == null }
            .sortedWith(compareByDescending<OcrEngine.Line> { houseNumber(it.text) != null }.thenByDescending { it.box.h })
            .take(2)
        if (fresh.isEmpty()) return
        for (l in fresh) recent[l.text.lowercase()] = now
        say(fresh.joinToString(" ") { "${it.text.trim()}, ${direction(it.box.cx, frame.width)}." })
    }

    private fun houseNumber(s: String): String? = Regex("^\\s*(\\d{1,6}[A-Za-z]?)\\b").find(s)?.groupValues?.get(1)
    private fun words(s: String) = s.lowercase().split(Regex("[^a-z0-9']+")).filter { it.length > 2 && it !in setOf("the", "and", "inc", "llc") }.toSet()

    fun close() { runCatching { lights?.close() }; runCatching { ocr?.close() } }
}

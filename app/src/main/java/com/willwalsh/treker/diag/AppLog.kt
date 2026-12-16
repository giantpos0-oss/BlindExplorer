package com.willwalsh.treker.diag

import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.accessibility.AccessibilityManager
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * BlindExplorer's one log, for every part of the app: speech, voice control, GPS, maps, guidance and crashes.
 * Lines go to a small file that survives restarts (and crashes), so a problem can be sent after it happens.
 * Nothing in it leaves the phone unless you share it yourself.
 */
object AppLog {
    private lateinit var dir: File
    private val writer = Executors.newSingleThreadExecutor()
    private val clock = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    private const val MAX_BYTES = 400_000L

    fun init(context: Context) {
        dir = File(context.filesDir, "logs").apply { mkdirs() }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            // Written straight away, not on the writer thread: the app is about to close.
            runCatching { append("CRASH", "on ${t.name}: ${android.util.Log.getStackTraceString(e)}", now = true) }
            previous?.uncaughtException(t, e)
        }
        i("App", "Started ${com.willwalsh.treker.BuildConfig.VERSION_NAME} (${com.willwalsh.treker.BuildConfig.FLAVOR})")
    }

    fun i(tag: String, msg: String) = append(tag, msg)
    fun e(tag: String, msg: String, t: Throwable? = null) = append(tag, "ERROR $msg" + (t?.let { ": " + android.util.Log.getStackTraceString(it) } ?: ""))

    private fun append(tag: String, msg: String, now: Boolean = false) {
        if (!::dir.isInitialized) return
        val line = "${clock.format(Date())} [$tag] $msg\n"
        val job = Runnable {
            runCatching {
                val f = File(dir, "app.log")
                if (f.length() > MAX_BYTES) { File(dir, "app.1.log").delete(); f.renameTo(File(dir, "app.1.log")) }
                File(dir, "app.log").appendText(line)
            }
        }
        if (now) job.run() else writer.execute(job)
    }

    /** Everything worth sending in one text: the phone, the app, its log, and Android's own log for BlindExplorer. */
    fun report(context: Context): String {
        val app = context.applicationContext as com.willwalsh.treker.TrekerApp
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val readers = runCatching {
            am.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .joinToString { it.resolveInfo.serviceInfo.packageName }
        }.getOrDefault("unknown")
        val s = app.settings
        val head = buildString {
            appendLine("BlindExplorer ${com.willwalsh.treker.BuildConfig.VERSION_NAME} (${com.willwalsh.treker.BuildConfig.VERSION_CODE}, ${com.willwalsh.treker.BuildConfig.FLAVOR})")
            appendLine("Phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Accessibility services on: $readers")
            appendLine("Speech engine: ${s.speechEngine.ifBlank { "phone default" }}, voice: ${s.speechVoice.ifBlank { "default" }}")
            appendLine("Live exploration: ${s.liveExploration}, voice control: ${s.voiceControl}, audio ducking: ${s.audioDucking}")
            appendLine("Time: ${Date()}")
        }
        writer.submit {}.get()   // let lines still being written land first
        val log = listOf("app.1.log", "app.log").map { File(dir, it) }.filter { it.exists() }.joinToString("") { it.readText() }
        val system = runCatching {
            val p = ProcessBuilder("logcat", "-d", "-v", "time", "-t", "1500", "--pid=${android.os.Process.myPid()}").redirectErrorStream(true).start()
            p.inputStream.bufferedReader().readText()
        }.getOrDefault("")
        return "$head\n=== BlindExplorer log ===\n$log\n=== Android log for this session ===\n$system"
    }

    /** Opens the share menu with the report attached as a text file, so it can go by email or any app. */
    fun share(context: Context) {
        val text = report(context)
        val f = File(context.cacheDir, "shared").apply { mkdirs() }.let { File(it, "BlindExplorer-logs.txt") }
        f.writeText(text)
        val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".logs", f)
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "BlindExplorer logs, version ${com.willwalsh.treker.BuildConfig.VERSION_NAME}")
            .putExtra(Intent.EXTRA_TEXT, "BlindExplorer logs are attached.")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Send logs").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Copies the report, for pasting into a message. */
    fun copy(context: Context) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("BlindExplorer logs", report(context).takeLast(200_000)))
    }

    fun clear() = writer.execute { File(dir, "app.log").delete(); File(dir, "app.1.log").delete() }
}

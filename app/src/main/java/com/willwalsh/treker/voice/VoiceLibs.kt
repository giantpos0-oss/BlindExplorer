package com.willwalsh.treker.voice

import com.willwalsh.treker.BuildConfig
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * Voice control's speech engines, downloaded the first time they're needed so the app itself stays
 * small: Vosk (about 9 megabytes) always, sherpa-onnx (about 5 megabytes) for Parakeet. Each is checked
 * against the checksum built into this version of BlindExplorer before it's used.
 */
class VoiceLibs(private val filesDir: File) {
    val dir = File(filesDir, "voice-libs").also { NativeLibs.dir = it }

    private fun ready(so: String, sha: String) = File(dir, so).let { it.exists() && sha256(it) == sha }

    // The Play Store version has both built in.
    val voskReady get() = BuildConfig.PLAY || ready("libvosk.so", BuildConfig.VOSK_SHA256)
    val sherpaReady get() = BuildConfig.PLAY || ready("libsherpa-onnx-jni.so", BuildConfig.SHERPA_SHA256)

    fun ensureVosk() {
        if (BuildConfig.PLAY) return
        if (!voskReady) fetch(BuildConfig.VOSK_LIBS, "libvosk.so", BuildConfig.VOSK_SHA256)
        // Vosk finds its library through JNA, by name; loading it here first makes that find this one.
        System.setProperty("jna.library.path", dir.path)
        System.load(File(dir, "libvosk.so").path)
    }

    fun ensureSherpa() {
        if (!sherpaReady) fetch(BuildConfig.SHERPA_LIBS, "libsherpa-onnx-jni.so", BuildConfig.SHERPA_SHA256)
    }

    fun deleteSherpa() { if (!BuildConfig.PLAY) File(dir, "libsherpa-onnx-jni.so").delete() }

    private fun fetch(zip: String, so: String, sha: String) {
        dir.mkdirs()
        val c = URL(VoiceControl.BASE + zip).openConnection() as HttpURLConnection
        c.connectTimeout = 20000; c.readTimeout = 60000
        if (c.responseCode != 200) throw IllegalStateException("the speech engine download failed (${c.responseCode})")
        val tmp = File(dir, "$so.part")
        ZipInputStream(c.inputStream).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.name == so) tmp.outputStream().use { z.copyTo(it) }
            }
        }
        c.disconnect()
        if (!tmp.exists() || sha256(tmp) != sha) { tmp.delete(); throw IllegalStateException("the speech engine download didn't check out") }
        tmp.renameTo(File(dir, so))
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input -> val b = ByteArray(1 shl 16); while (true) { val n = input.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}

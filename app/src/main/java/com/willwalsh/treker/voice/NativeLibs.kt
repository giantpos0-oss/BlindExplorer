package com.willwalsh.treker.voice

import java.io.File

/**
 * Loads voice control's native libraries from where BlindExplorer downloaded them (see VoiceLibs),
 * since they aren't in the app. sherpa-onnx's classes call this instead of System.loadLibrary; the build
 * changes that one call (see redirectLoadLibrary in app/build.gradle.kts).
 */
object NativeLibs {
    @Volatile var dir: File? = null

    @JvmStatic
    fun loadLibrary(name: String) {
        if (com.willwalsh.treker.BuildConfig.PLAY) { System.loadLibrary(name); return }
        val f = dir?.let { File(it, "lib$name.so") }
        if (f != null && f.exists()) System.load(f.path) else System.loadLibrary(name)
    }
}

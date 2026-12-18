import java.io.ByteArrayOutputStream
import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

buildscript {
    // Rewrites one call in sherpa-onnx's classes; see redirectLoadLibrary.
    repositories { mavenCentral() }
    dependencies { classpath("org.ow2.asm:asm:9.7.1") }
}

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

/**
 * Voice control's speech engines, kept out of the app so it stays small; BlindExplorer downloads them
 * only when voice control is turned on (see voice/VoiceLibs.kt):
 *
 * - sherpa-onnx (Apache 2.0, k2-fsa) runs the Parakeet speech model. Its Android library comes from its
 *   GitHub release. Its Kotlin classes stay in the app, changed only so they load their native library
 *   from the download instead of from the app. Its ONNX Runtime library, newer than the camera's, is the
 *   one packaged, so both the camera and voice control use it.
 * - Vosk (Apache 2.0, Alpha Cephei) listens for wake up and go to sleep. Its native library is left out
 *   of the app the same way.
 *
 * The native libraries are zipped into build/voice-libs, published by the build workflow on the
 * "models" release, and checked against their SHA-256 when downloaded.
 */
val sherpaVersion = "2.0.3"
val voskVersion = "0.3.47"
val sherpaDir = layout.buildDirectory.dir("sherpa").get().asFile
val sherpaAar = File(sherpaDir, "sherpa-onnx-$sherpaVersion-arm64.aar")
val sherpaJni = File(sherpaDir, "jniLibs")
val voiceLibsDir = layout.buildDirectory.dir("voice-libs").get().asFile
val sherpaZip = "voice-libs-sherpa-$sherpaVersion-arm64.zip"
val voskZip = "voice-libs-vosk-$voskVersion-arm64.zip"

fun download(url: String, to: File) {
    if (to.exists() && to.length() > 100_000) return
    to.parentFile.mkdirs()
    URI(url).toURL().openStream().use { input -> to.outputStream().use { input.copyTo(it) } }
}

fun sha256(f: File): String = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }

fun zipOne(so: File, zip: File) {
    ZipOutputStream(zip.outputStream()).use { out ->
        out.putNextEntry(ZipEntry(so.name)); so.inputStream().use { it.copyTo(out) }; out.closeEntry()
    }
}

/** System.loadLibrary in sherpa-onnx's classes becomes NativeLibs.loadLibrary, which loads the download. */
fun redirectLoadLibrary(bytes: ByteArray): ByteArray {
    val reader = org.objectweb.asm.ClassReader(bytes)
    val writer = org.objectweb.asm.ClassWriter(reader, 0)
    reader.accept(object : org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9, writer) {
        override fun visitMethod(access: Int, name: String?, desc: String?, sig: String?, ex: Array<out String>?): org.objectweb.asm.MethodVisitor {
            val mv = super.visitMethod(access, name, desc, sig, ex)
            return object : org.objectweb.asm.MethodVisitor(org.objectweb.asm.Opcodes.ASM9, mv) {
                override fun visitMethodInsn(op: Int, owner: String?, n: String?, d: String?, itf: Boolean) {
                    if (op == org.objectweb.asm.Opcodes.INVOKESTATIC && owner == "java/lang/System" && n == "loadLibrary")
                        super.visitMethodInsn(op, "com/willwalsh/treker/voice/NativeLibs", "loadLibrary", d, false)
                    else super.visitMethodInsn(op, owner, n, d, itf)
                }
            }
        }
    }, 0)
    return writer.toByteArray()
}

fun prepareVoice(): Pair<String, String> {
    val ort = File(sherpaJni, "arm64-v8a/libonnxruntime.so")
    val sherpaSo = File(voiceLibsDir, "libsherpa-onnx-jni.so")
    val voskSo = File(voiceLibsDir, "libvosk.so")
    if (!(sherpaAar.exists() && ort.exists() && sherpaSo.exists())) {
        val full = File(sherpaDir, "sherpa-onnx-$sherpaVersion.aar")
        download("https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaVersion/sherpa-onnx-$sherpaVersion.aar", full)
        voiceLibsDir.mkdirs()
        ZipFile(full).use { zip ->
            ZipOutputStream(sherpaAar.outputStream()).use { out ->
                for (e in zip.entries()) {
                    when {
                        e.name == "jni/arm64-v8a/libonnxruntime.so" -> { ort.parentFile.mkdirs(); zip.getInputStream(e).use { i -> ort.outputStream().use { i.copyTo(it) } } }
                        e.name == "jni/arm64-v8a/libsherpa-onnx-jni.so" -> zip.getInputStream(e).use { i -> sherpaSo.outputStream().use { i.copyTo(it) } }
                        e.name.startsWith("jni/") -> {}
                        e.name == "classes.jar" -> {
                            val inner = ByteArrayOutputStream()
                            ZipInputStream(zip.getInputStream(e)).use { zin ->
                                ZipOutputStream(inner).use { zout ->
                                    while (true) {
                                        val c = zin.nextEntry ?: break
                                        zout.putNextEntry(ZipEntry(c.name))
                                        if (!c.isDirectory) {
                                            val b = zin.readBytes()
                                            zout.write(if (c.name.endsWith(".class")) redirectLoadLibrary(b) else b)
                                        }
                                        zout.closeEntry()
                                    }
                                }
                            }
                            out.putNextEntry(ZipEntry(e.name)); out.write(inner.toByteArray()); out.closeEntry()
                        }
                        else -> { out.putNextEntry(ZipEntry(e.name)); if (!e.isDirectory) zip.getInputStream(e).use { it.copyTo(out) }; out.closeEntry() }
                    }
                }
            }
        }
    }
    if (!voskSo.exists()) {
        val aar = File(sherpaDir, "vosk-android-$voskVersion.aar")
        download("https://repo1.maven.org/maven2/com/alphacephei/vosk-android/$voskVersion/vosk-android-$voskVersion.aar", aar)
        ZipFile(aar).use { zip -> zip.getInputStream(zip.getEntry("jni/arm64-v8a/libvosk.so")).use { i -> voskSo.outputStream().use { i.copyTo(it) } } }
    }
    zipOne(sherpaSo, File(voiceLibsDir, sherpaZip))
    zipOne(voskSo, File(voiceLibsDir, voskZip))
    return sha256(sherpaSo) to sha256(voskSo)
}
val (sherpaSha, voskSha) = prepareVoice()

/** The Play Store version has the voice engines built in, since Play doesn't allow apps to download code. */
val playJni = layout.buildDirectory.dir("play-jni").get().asFile.also { d ->
    File(d, "arm64-v8a").mkdirs()
    File(voiceLibsDir, "libsherpa-onnx-jni.so").copyTo(File(d, "arm64-v8a/libsherpa-onnx-jni.so"), overwrite = true)
}

android {
    namespace = "com.willwalsh.treker"
    compileSdk = 36
    // The NDK is only used to strip debugging data from the routing engine, which shrinks the app a lot.
    listOf("ANDROID_NDK_LATEST_HOME", "ANDROID_NDK_HOME", "ANDROID_NDK_ROOT", "ANDROID_NDK")
        .mapNotNull { System.getenv(it) }
        .plus(listOfNotNull(System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT")).flatMap { sdk ->
            file("$sdk/ndk").listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.name }?.map { it.path }.orEmpty()
        })
        .firstOrNull { file("$it/source.properties").exists() }
        ?.let { path ->
            ndkPath = path
            // ndkVersion must match the NDK found, or the build refuses to use it.
            file("$path/source.properties").readLines().firstOrNull { it.startsWith("Pkg.Revision") }
                ?.substringAfter("=")?.trim()?.let { ndkVersion = it }
        }

    defaultConfig {
        applicationId = "com.willwalsh.treker"
        minSdk = 26
        targetSdk = 36
        versionCode = 65
        versionName = "0.12.16"
        // Only 64-bit ARM, which every Android phone from the last several years uses. Including the
        // routing engine for every processor type made the download nearly 500 megabytes.
        ndk { abiFilters += listOf("arm64-v8a") }
        // The voice engines BlindExplorer downloads, and their checksums (see prepareVoice).
        buildConfigField("String", "SHERPA_LIBS", "\"$sherpaZip\"")
        buildConfigField("String", "SHERPA_SHA256", "\"$sherpaSha\"")
        buildConfigField("String", "VOSK_LIBS", "\"$voskZip\"")
        buildConfigField("String", "VOSK_SHA256", "\"$voskSha\"")
    }

    // Two versions from the same code:
    // - github: the download on GitHub, which updates itself and downloads voice control's engines.
    // - play: the Google Play Store version (an app bundle), with the engines built in and updates left
    //   to the Play Store, as Play's rules require.
    flavorDimensions += "store"
    productFlavors {
        create("github") { dimension = "store"; buildConfigField("boolean", "PLAY", "false") }
        create("play") {
            dimension = "store"; buildConfigField("boolean", "PLAY", "true")
            // Meta glasses: BlindExplorer's app ID in Meta's Wearables Developer Center, and its client
            // token (GitHub secret MWDAT_CLIENT_TOKEN). The real ID is used only with the token; without
            // the token both are 0, which work only with Developer Mode on in the Meta AI app.
            val mwdatToken = System.getenv("MWDAT_CLIENT_TOKEN")?.takeIf { it.isNotBlank() }
            manifestPlaceholders["mwdat_application_id"] = if (mwdatToken != null) "1718789603202654" else "0"
            manifestPlaceholders["mwdat_client_token"] = mwdatToken ?: "0"
        }
    }

    // Release builds are signed with Treker's own key (GitHub secret TREKER_SIGNING), so every new
    // version installs over the old one. Without the secret, the debug key is used.
    val keystorePath: String? = System.getenv("TREKER_KEYSTORE")
    signingConfigs {
        if (keystorePath != null) {
            create("treker") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("TREKER_KEY_PASSWORD")
                keyAlias = "treker"
                keyPassword = System.getenv("TREKER_KEY_PASSWORD")
                storeType = "PKCS12"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("treker") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    // The user guide and release notes (docs/*.md) are bundled so Help works offline.
    sourceSets { getByName("main") {
        assets.srcDir(rootProject.file("docs"))
        jniLibs.srcDir(sherpaJni)
    }
    getByName("play") { jniLibs.srcDir(playJni) } }
    androidResources { noCompress += listOf("onnx") }
    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
        jniLibs {
            // Compressed in the app, so the download is much smaller; Android unpacks them when installing.
            useLegacyPackaging = true
            // The camera's ONNX Runtime and sherpa-onnx's: one copy, sherpa-onnx's newer one (see above).
            pickFirsts += "lib/arm64-v8a/libonnxruntime.so"
            pickFirsts += "lib/arm64-v8a/libonnxruntime4j_jni.so"
        }
    }
    testOptions { unitTests.isReturnDefaultValues = true }
}

// The GitHub version downloads Vosk's native library with voice control instead (see prepareVoice);
// the Play version keeps it.
androidComponents {
    onVariants(selector().withFlavor("store" to "github")) { v ->
        v.packaging.jniLibs.excludes.add("lib/arm64-v8a/libvosk.so")
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.05.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    // Camera help: crosswalk alignment, reading addresses, spotting traffic lights. All on the phone.
    val camerax = "1.4.2"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    // The camera's ONNX Runtime Java API. Its native library is sherpa-onnx's newer one (see sherpaVersion
    // above); src/main/jniLibs has its JNI bridge with the version it asks for changed from 1.22.0 to
    // 1.28.2, the only change, since the newer library serves the older API.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    // Voice control: Vosk, offline speech recognition (Apache 2.0), for the wake word and as a fallback.
    implementation("com.alphacephei:vosk-android:0.3.47")
    implementation("net.java.dev.jna:jna:5.13.0@aar")
    // Voice control: Parakeet, through sherpa-onnx, for what each command says.
    implementation(files(sherpaAar))
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-service:2.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    // Valhalla routing engine, running on the phone against the downloaded map's routing tiles.
    implementation("io.github.rallista:valhalla-mobile:0.6.6")
    implementation("io.github.rallista:valhalla-models-config:0.6.0")

    // Meta AI glasses, Play Store version only: Meta's Wearables Device Access Toolkit. It's closed
    // source under Meta's developer terms, so the GitHub version, which is all open source, leaves it out.
    val mwdat = "1.2.0"
    "playImplementation"("com.meta.wearable:mwdat-core:$mwdat")
    "playImplementation"("com.meta.wearable:mwdat-inputs:$mwdat")
    "playImplementation"("com.meta.wearable:mwdat-speech:$mwdat")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

import java.net.URI
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

/**
 * sherpa-onnx (Apache 2.0, k2-fsa), which runs the Parakeet speech model for voice control. Its Android
 * library comes from its GitHub release. Only the arm64 part is kept. Its ONNX Runtime library, newer
 * than the camera's, is the one packaged, so both the camera and voice control use it.
 */
val sherpaVersion = "2.0.3"
val sherpaDir = layout.buildDirectory.dir("sherpa").get().asFile
val sherpaAar = File(sherpaDir, "sherpa-onnx-$sherpaVersion-arm64.aar")
val sherpaJni = File(sherpaDir, "jniLibs")
fun prepareSherpa() {
    val ort = File(sherpaJni, "arm64-v8a/libonnxruntime.so")
    if (sherpaAar.exists() && ort.exists()) return
    sherpaDir.mkdirs()
    val full = File(sherpaDir, "sherpa-onnx-$sherpaVersion.aar")
    if (!full.exists() || full.length() < 1_000_000) {
        val url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaVersion/sherpa-onnx-$sherpaVersion.aar"
        URI(url).toURL().openStream().use { input -> full.outputStream().use { input.copyTo(it) } }
    }
    ZipFile(full).use { zip ->
        ZipOutputStream(sherpaAar.outputStream()).use { out ->
            for (e in zip.entries()) {
                if (e.name.startsWith("jni/") && !e.name.startsWith("jni/arm64-v8a/")) continue
                if (e.name == "jni/arm64-v8a/libonnxruntime.so") {
                    ort.parentFile.mkdirs()
                    zip.getInputStream(e).use { input -> ort.outputStream().use { input.copyTo(it) } }
                    continue
                }
                out.putNextEntry(ZipEntry(e.name))
                if (!e.isDirectory) zip.getInputStream(e).use { it.copyTo(out) }
                out.closeEntry()
            }
        }
    }
}
prepareSherpa()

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
        versionCode = 37
        versionName = "0.7.2"
        // Only 64-bit ARM, which every Android phone from the last several years uses. Including the
        // routing engine for every processor type made the download nearly 500 megabytes.
        ndk { abiFilters += listOf("arm64-v8a") }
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
    } }
    androidResources { noCompress += listOf("onnx") }
    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
        jniLibs {
            useLegacyPackaging = false
            // The camera's ONNX Runtime and sherpa-onnx's: one copy, sherpa-onnx's newer one (see above).
            pickFirsts += "lib/arm64-v8a/libonnxruntime.so"
            pickFirsts += "lib/arm64-v8a/libonnxruntime4j_jni.so"
        }
    }
    testOptions { unitTests.isReturnDefaultValues = true }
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

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

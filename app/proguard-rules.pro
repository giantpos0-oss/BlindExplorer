# Valhalla's Kotlin wrapper reads and writes its config and responses with Moshi through
# Kotlin reflection, so its model classes and Kotlin metadata must survive shrinking.
-keep class com.valhalla.** { *; }
-keep class com.osrm.** { *; }
-keep class kotlin.Metadata { *; }
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
-dontwarn com.osrm.**

# ONNX Runtime calls into its Java classes from native code.
-keep class ai.onnxruntime.** { *; }

# Vosk reaches its native library through JNA.
-keep class com.sun.jna.** { *; }
-keep class org.vosk.** { *; }
-dontwarn java.awt.**

# sherpa-onnx calls into Kotlin classes from its native code.
-keep class com.k2fsa.sherpa.onnx.** { *; }

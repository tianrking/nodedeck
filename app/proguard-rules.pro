# Kotlinx Serialization
-keepattributes *Annotation*, InnerClasses, Signature
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keepclassmembers class eu.w0x7ce.nodedeck.** { kotlinx.serialization.KSerializer serializer(...); }

# USB Serial Drivers
-keep class com.hoho.android.usbserial.** { *; }

# ONNX Runtime Mobile (JNI native bindings)
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# Google MediaPipe Tasks Vision
-keep class com.google.mediapipe.** { *; }
-keep class com.google.protobuf.** { *; }
-dontwarn com.google.mediapipe.**
-dontwarn com.google.auto.value.**

# Google Play Billing Library
-keep class com.android.billingclient.api.** { *; }
-dontwarn com.android.billingclient.**

# ARCore
-keep class com.google.ar.core.** { *; }
-dontwarn com.google.ar.core.**

# Networking (Java-WebSocket / OkHttp)
-keep class org.java_websocket.** { *; }
-dontwarn org.java_websocket.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.slf4j.**
-dontwarn javax.annotation.**
-dontwarn javax.lang.model.**
-dontwarn autovalue.**

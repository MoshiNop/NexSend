# Keep JNI bridge classes, members, and callback listeners invoked by libnexsend_ffi.so
-keep class app.nexsend.bridge.** { *; }
-keepclassmembers class app.nexsend.bridge.** { *; }
-keep class app.nexsend.bridge.NexSendAndroidBridge$* { *; }
-keepclassmembers class app.nexsend.bridge.NexSendAndroidBridge$* { *; }

-keep class app.nexsend.service.** { *; }
-keepclassmembers class app.nexsend.service.** { *; }

-keepclasseswithmembernames class * {
    native <methods>;
}

# Keep ML Kit Barcode Scanning & CameraX classes used via reflection in release builds
-keep class com.google.mlkit.vision.barcode.** { *; }
-keep class com.google.mlkit.vision.common.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_barcode.** { *; }
-keep class androidx.camera.** { *; }
-dontwarn javax.annotation.**
-dontwarn com.google.errorprone.annotations.**

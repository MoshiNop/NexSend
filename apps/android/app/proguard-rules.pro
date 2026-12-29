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

# Keep CameraX classes used via reflection in release builds
-keep class androidx.camera.** { *; }
-dontwarn javax.annotation.**
-dontwarn com.google.errorprone.annotations.**

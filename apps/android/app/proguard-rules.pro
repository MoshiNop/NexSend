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

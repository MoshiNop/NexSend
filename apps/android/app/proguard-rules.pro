# Keep JNI bridge methods called from or into libnexsend_ffi.so
-keep class app.nexsend.bridge.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}


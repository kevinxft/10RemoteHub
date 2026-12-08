# Keep JNI facade and all native methods bound by libremotehub_ffi.so
-keep class org.remotehub.android.core.NativeBridge { *; }
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# Universal Android Flasher — R8 Release Shrinking Rules

# Preserve readable stack traces for otg_trace.log diagnostics
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# Shizuku IPC, AIDL & binder wrappers
-keep class rikka.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-keep class moe.shizuku.** { *; }
-dontwarn moe.shizuku.**

# LSPosed HiddenApiBypass (used for automatic USB-C host/source role switching via Shizuku)
-keep class org.lsposed.hiddenapibypass.** { *; }
-dontwarn org.lsposed.hiddenapibypass.**
-dontwarn sun.misc.Unsafe
-dontwarn dalvik.system.VMRuntime
-dontwarn android.os.ServiceManager
-dontwarn android.app.ActivityThread

# Gson JSON parser & tree model
-keep class com.google.gson.** { *; }
-dontwarn com.google.gson.**

# Kotlin coroutines & Android USB reflection targets
-dontwarn kotlinx.coroutines.**
-dontwarn android.hardware.usb.**

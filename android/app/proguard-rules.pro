# FlipPad Production R8 / ProGuard Rules

# Preserve app entry points, Bluetooth HID callbacks, service & receiver entry points
-keep class dev.flippad.FlipPadApp { *; }
-keep class dev.flippad.MainActivity { *; }
-keep class dev.flippad.bluetooth.BluetoothHidService { *; }
-keep class dev.flippad.service.FlipPadTileService { *; }
-keep class dev.flippad.updater.UpdateCleanupReceiver { *; }
-keepclassmembers class * extends android.bluetooth.BluetoothHidDevice$Callback {
    public *;
}

# Preserve enum value names for manual JSON serialization/deserialization
-keepclassmembers enum dev.flippad.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Keep Kotlin coroutines, metadata & stack trace line numbers safely
-keepattributes Signature, InnerClasses, EnclosingMethod
-keepattributes RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations
-keepattributes SourceFile, LineNumberTable
-renamesourcefileattribute SourceFile
-dontwarn kotlinx.coroutines.**

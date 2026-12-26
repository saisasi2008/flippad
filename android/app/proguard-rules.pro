# FlipPad Production R8 / ProGuard Rules

# Preserve app entry points, Bluetooth HID callbacks & service entry points
-keep class dev.flippad.FlipPadApp { *; }
-keep class dev.flippad.MainActivity { *; }
-keep class dev.flippad.bluetooth.BluetoothHidService { *; }
-keep class dev.flippad.service.FlipPadTileService { *; }
-keepclassmembers class * extends android.bluetooth.BluetoothHidDevice$Callback {
    public *;
}

# Preserve JSON-serialized domain & data models
-keep class dev.flippad.data.** { *; }
-keep class dev.flippad.domain.** { *; }
-keep class dev.flippad.transport.WireMessage** { *; }

# Keep Kotlin coroutines & metadata safely
-keepattributes Signature, InnerClasses, EnclosingMethod
-keepattributes RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations
-dontwarn kotlinx.coroutines.**

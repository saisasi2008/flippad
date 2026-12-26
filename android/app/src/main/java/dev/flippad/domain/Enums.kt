package dev.flippad.domain

enum class TargetOs {
    WINDOWS,
    LINUX,
    MACOS,
}

enum class TransportMode {
    BLUETOOTH_HID,
    WIFI_UDP,
    USB_ADB,
}

enum class HidDescriptorProfile {
    COMBO_ALL,
    MOUSE_KB_MEDIA,
}

enum class LinkState {
    IDLE,
    CONNECTING,
    CONNECTED,
    ERROR,
}

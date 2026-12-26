package dev.flippad.bluetooth

import dev.flippad.domain.ConsumerControl
import dev.flippad.domain.GamepadState
import dev.flippad.domain.HidDescriptorProfile
import dev.flippad.domain.KeyModifiers
import dev.flippad.domain.MouseButtons
import dev.flippad.domain.MouseState
import dev.flippad.domain.PointerMath
import kotlin.math.roundToInt

/**
 * Valid USB HID 1.11 composite report descriptors and matching payload builders
 * for Android's [android.bluetooth.BluetoothHidDevice.sendReport].
 *
 * Note: Android's Bluetooth HID stack prepends the Report ID byte automatically,
 * so builder outputs exclude the Report ID prefix.
 */
object FlipPadHidDescriptor {
    const val REPORT_ID_KEYBOARD: Int = 1
    const val REPORT_ID_MOUSE: Int = 2
    const val REPORT_ID_CONSUMER: Int = 3
    const val REPORT_ID_GAMEPAD: Int = 4
    const val REPORT_ID_BATTERY: Int = 5

    const val KEYBOARD_REPORT_BYTES: Int = 8
    const val MOUSE_REPORT_BYTES: Int = 5
    const val CONSUMER_REPORT_BYTES: Int = 2
    const val GAMEPAD_REPORT_BYTES: Int = 9
    const val BATTERY_REPORT_BYTES: Int = 1

    const val MAX_KEYS_IN_REPORT: Int = 6

    private val keyboardSection: ByteArray = bytes(
        0x05, 0x01,       // Usage Page (Generic Desktop)
        0x09, 0x06,       // Usage (Keyboard)
        0xA1, 0x01,       // Collection (Application)
        0x85, 0x01,       //   Report ID (1)
        // Modifier byte (8 bits)
        0x05, 0x07,       //   Usage Page (Keyboard/Keypad)
        0x19, 0xE0,       //   Usage Minimum (Left Control)
        0x29, 0xE7,       //   Usage Maximum (Right GUI)
        0x15, 0x00,       //   Logical Minimum (0)
        0x25, 0x01,       //   Logical Maximum (1)
        0x75, 0x01,       //   Report Size (1)
        0x95, 0x08,       //   Report Count (8)
        0x81, 0x02,       //   Input (Data, Variable, Absolute)
        // Reserved byte (8 bits)
        0x95, 0x01,       //   Report Count (1)
        0x75, 0x08,       //   Report Size (8)
        0x81, 0x01,       //   Input (Constant)
        // LED Output report (5 bits LED + 3 bits padding)
        0x95, 0x05,       //   Report Count (5)
        0x75, 0x01,       //   Report Size (1)
        0x05, 0x08,       //   Usage Page (LEDs)
        0x19, 0x01,       //   Usage Minimum (Num Lock)
        0x29, 0x05,       //   Usage Maximum (Kana)
        0x91, 0x02,       //   Output (Data, Variable, Absolute)
        0x95, 0x01,       //   Report Count (1)
        0x75, 0x03,       //   Report Size (3)
        0x91, 0x01,       //   Output (Constant)
        // Key array (6 bytes)
        0x95, 0x06,       //   Report Count (6)
        0x75, 0x08,       //   Report Size (8)
        0x15, 0x00,       //   Logical Minimum (0)
        0x26, 0xE7, 0x00, //   Logical Maximum (231)
        0x05, 0x07,       //   Usage Page (Keyboard/Keypad)
        0x19, 0x00,       //   Usage Minimum (0)
        0x2A, 0xE7, 0x00, //   Usage Maximum (231)
        0x81, 0x00,       //   Input (Data, Array, Absolute)
        0xC0,             // End Collection
    )

    private val mouseSection: ByteArray = bytes(
        0x05, 0x01,       // Usage Page (Generic Desktop)
        0x09, 0x02,       // Usage (Mouse)
        0xA1, 0x01,       // Collection (Application)
        0x85, 0x02,       //   Report ID (2)
        0x09, 0x01,       //   Usage (Pointer)
        0xA1, 0x00,       //   Collection (Physical)
        // 5 Buttons + 3-bit pad
        0x05, 0x09,       //     Usage Page (Button)
        0x19, 0x01,       //     Usage Minimum (Button 1)
        0x29, 0x05,       //     Usage Maximum (Button 5)
        0x15, 0x00,       //     Logical Minimum (0)
        0x25, 0x01,       //     Logical Maximum (1)
        0x75, 0x01,       //     Report Size (1)
        0x95, 0x05,       //     Report Count (5)
        0x81, 0x02,       //     Input (Data, Variable, Absolute)
        0x75, 0x03,       //     Report Size (3)
        0x95, 0x01,       //     Report Count (1)
        0x81, 0x01,       //     Input (Constant)
        // Signed 8-bit X, Y, Wheel
        0x05, 0x01,       //     Usage Page (Generic Desktop)
        0x09, 0x30,       //     Usage (X)
        0x09, 0x31,       //     Usage (Y)
        0x09, 0x38,       //     Usage (Wheel)
        0x15, 0x81,       //     Logical Minimum (-127)
        0x25, 0x7F,       //     Logical Maximum (127)
        0x75, 0x08,       //     Report Size (8)
        0x95, 0x03,       //     Report Count (3)
        0x81, 0x06,       //     Input (Data, Variable, Relative)
        // Signed 8-bit AC Pan (horizontal scroll) with explicit global items for Windows hidparse.sys
        0x05, 0x0C,       //     Usage Page (Consumer)
        0x0A, 0x38, 0x02, //     Usage (AC Pan)
        0x15, 0x81,       //     Logical Minimum (-127)
        0x25, 0x7F,       //     Logical Maximum (127)
        0x75, 0x08,       //     Report Size (8)
        0x95, 0x01,       //     Report Count (1)
        0x81, 0x06,       //     Input (Data, Variable, Relative)
        0xC0,             //   End Collection (Physical)
        0xC0,             // End Collection (Application)
    )

    private val consumerSection: ByteArray = bytes(
        0x05, 0x0C,       // Usage Page (Consumer)
        0x09, 0x01,       // Usage (Consumer Control)
        0xA1, 0x01,       // Collection (Application)
        0x85, 0x03,       //   Report ID (3)
        0x15, 0x00,       //   Logical Minimum (0)
        0x26, 0xFF, 0x03, //   Logical Maximum (1023)
        0x19, 0x00,       //   Usage Minimum (0)
        0x2A, 0xFF, 0x03, //   Usage Maximum (1023)
        0x75, 0x10,       //   Report Size (16)
        0x95, 0x01,       //   Report Count (1)
        0x81, 0x00,       //   Input (Data, Array, Absolute)
        0xC0,             // End Collection
    )

    private val gamepadSection: ByteArray = bytes(
        0x05, 0x01,       // Usage Page (Generic Desktop)
        0x09, 0x05,       // Usage (Gamepad)
        0xA1, 0x01,       // Collection (Application)
        0x85, 0x04,       //   Report ID (4)
        // Sticks: LX, LY, RX, RY (signed 8-bit -127..127)
        0x09, 0x30,       //   Usage (X)
        0x09, 0x31,       //   Usage (Y)
        0x09, 0x32,       //   Usage (Z)
        0x09, 0x35,       //   Usage (Rz)
        0x15, 0x81,       //   Logical Minimum (-127)
        0x25, 0x7F,       //   Logical Maximum (127)
        0x75, 0x08,       //   Report Size (8)
        0x95, 0x04,       //   Report Count (4)
        0x81, 0x02,       //   Input (Data, Variable, Absolute)
        // Triggers: LT (Rx), RT (Ry) on Generic Desktop page (0x01) to avoid Windows DirectInput
        // GUID_YAxis / GUID_RzAxis aliasing bugs caused by Simulation Controls Brake/Accelerator.
        0x09, 0x33,       //   Usage (Rx)
        0x09, 0x34,       //   Usage (Ry)
        0x15, 0x00,       //   Logical Minimum (0)
        0x26, 0xFF, 0x00, //   Logical Maximum (255)
        0x75, 0x08,       //   Report Size (8)
        0x95, 0x02,       //   Report Count (2)
        0x81, 0x02,       //   Input (Data, Variable, Absolute)
        // 4-bit Hat Switch D-pad (1..8, 0 = neutral null state) + 4-bit pad
        // Omits optional Physical Min/Max/Unit items to keep COMBO_ALL <= 240 bytes for Android 11 / MediaTek SDP limits.
        0x05, 0x01,       //   Usage Page (Generic Desktop)
        0x09, 0x39,       //   Usage (Hat switch)
        0x15, 0x01,       //   Logical Minimum (1)
        0x25, 0x08,       //   Logical Maximum (8)
        0x75, 0x04,       //   Report Size (4)
        0x95, 0x01,       //   Report Count (1)
        0x81, 0x42,       //   Input (Data, Variable, Absolute, Null State)
        0x81, 0x01,       //   Input (Constant) - 4-bit pad (reuses Size=4, Count=1)
        // 16 Buttons (2 bytes LE)
        0x05, 0x09,       //   Usage Page (Button)
        0x19, 0x01,       //   Usage Minimum (Button 1)
        0x29, 0x10,       //   Usage Maximum (Button 16)
        0x15, 0x00,       //   Logical Minimum (0)
        0x25, 0x01,       //   Logical Maximum (1)
        0x75, 0x01,       //   Report Size (1)
        0x95, 0x10,       //   Report Count (16)
        0x81, 0x02,       //   Input (Data, Variable, Absolute)
        0xC0,             // End Collection
    )

    private val batterySection: ByteArray = bytes(
        0x05, 0x06,       // Usage Page (Generic Device Controls)
        0x09, 0x20,       // Usage (Battery Strength)
        0xA1, 0x01,       // Collection (Application)
        0x85, 0x05,       //   Report ID (5)
        0x15, 0x00,       //   Logical Minimum (0)
        0x25, 0x64,       //   Logical Maximum (100)
        0x75, 0x08,       //   Report Size (8)
        0x95, 0x01,       //   Report Count (1)
        0x81, 0x02,       //   Input (Data, Variable, Absolute)
        0xC0,             // End Collection
    )

    // Kept <= 240 bytes (omitting optional Battery report ID 5 in COMBO_ALL) because
    // MediaTek Android 11 HID_DevAddRecord silently drops SDP records > ~255 bytes.
    private val comboAllDescriptor: ByteArray = concat(
        keyboardSection,
        mouseSection,
        consumerSection,
        gamepadSection,
    )

    private val mouseKbMediaDescriptor: ByteArray = concat(
        keyboardSection,
        mouseSection,
        consumerSection,
        batterySection,
    )

    fun descriptorFor(profile: HidDescriptorProfile): ByteArray = when (profile) {
        HidDescriptorProfile.COMBO_ALL -> comboAllDescriptor.copyOf()
        HidDescriptorProfile.MOUSE_KB_MEDIA -> mouseKbMediaDescriptor.copyOf()
    }

    fun reportIdsFor(profile: HidDescriptorProfile): Set<Int> = when (profile) {
        HidDescriptorProfile.COMBO_ALL -> setOf(
            REPORT_ID_KEYBOARD,
            REPORT_ID_MOUSE,
            REPORT_ID_CONSUMER,
            REPORT_ID_GAMEPAD,
        )
        HidDescriptorProfile.MOUSE_KB_MEDIA -> setOf(
            REPORT_ID_KEYBOARD,
            REPORT_ID_MOUSE,
            REPORT_ID_CONSUMER,
            REPORT_ID_BATTERY,
        )
    }

    fun supportsReportId(profile: HidDescriptorProfile, reportId: Int): Boolean =
        reportId in reportIdsFor(profile)

    fun buildKeyboardReport(modifiers: Int, usages: List<Int>): ByteArray {
        val report = ByteArray(KEYBOARD_REPORT_BYTES)
        report[0] = (modifiers and KeyModifiers.ALL_MASK).toByte()
        report[1] = 0
        val filtered = usages.filter { it in 1..0xE7 }.distinct().take(MAX_KEYS_IN_REPORT)
        filtered.forEachIndexed { idx, usage ->
            report[2 + idx] = usage.toByte()
        }
        return report
    }

    fun buildMouseReport(state: MouseState): ByteArray = buildMouseReport(
        dx = state.dx,
        dy = state.dy,
        wheel = state.wheel,
        pan = state.pan,
        buttons = state.buttons,
    )

    fun buildMouseReport(
        dx: Int,
        dy: Int,
        wheel: Int = 0,
        pan: Int = 0,
        buttons: Int = 0,
    ): ByteArray = byteArrayOf(
        (buttons and MouseButtons.ALL_MASK).toByte(),
        clampSignedAxis(dx),
        clampSignedAxis(dy),
        clampSignedAxis(wheel),
        clampSignedAxis(pan),
    )

    /**
     * 3-byte USB HID Boot Protocol mouse report (`[buttons(3-bit), dx, dy]`) used when
     * a host switches the Bluetooth HID link to [android.bluetooth.BluetoothHidDevice.PROTOCOL_BOOT_MODE].
     */
    fun buildBootMouseReport(state: MouseState): ByteArray = byteArrayOf(
        (state.buttons and 0x07).toByte(),
        clampSignedAxis(state.dx),
        clampSignedAxis(state.dy),
    )

    fun buildConsumerReport(control: ConsumerControl?): ByteArray =
        buildConsumerReport(control?.usageId ?: 0)

    fun buildConsumerReport(usageId: Int): ByteArray {
        val clamped = usageId.coerceIn(0, 0x03FF)
        return byteArrayOf(
            (clamped and 0xFF).toByte(),
            ((clamped ushr 8) and 0xFF).toByte(),
        )
    }

    fun buildGamepadReport(state: GamepadState): ByteArray {
        val lx = floatStickToSignedByte(state.lx)
        val ly = floatStickToSignedByte(state.ly)
        val rx = floatStickToSignedByte(state.rx)
        val ry = floatStickToSignedByte(state.ry)
        val lt = floatTriggerToUnsignedByte(state.lt)
        val rt = floatTriggerToUnsignedByte(state.rt)
        val hat = hatValue(state.dpadX, state.dpadY) and 0x0F
        val buttons = state.buttons and 0xFFFF
        return byteArrayOf(
            lx,
            ly,
            rx,
            ry,
            lt,
            rt,
            hat.toByte(),
            (buttons and 0xFF).toByte(),
            ((buttons ushr 8) and 0xFF).toByte(),
        )
    }

    fun buildBatteryReport(percent: Int): ByteArray =
        byteArrayOf(percent.coerceIn(0, 100).toByte())

    /**
     * Converts screen-oriented D-pad axes (`dpadX` -1=left..1=right, `dpadY` -1=up..1=down)
     * into HID Hat Switch encoding (`0`=neutral null state, `1`=N, `2`=NE, `3`=E, `4`=SE,
     * `5`=S, `6`=SW, `7`=W, `8`=NW).
     */
    fun hatValue(dpadX: Int, dpadY: Int): Int {
        val x = dpadX.coerceIn(-1, 1)
        val y = dpadY.coerceIn(-1, 1)
        return when {
            x == 0 && y < 0 -> 1
            x > 0 && y < 0 -> 2
            x > 0 && y == 0 -> 3
            x > 0 && y > 0 -> 4
            x == 0 && y > 0 -> 5
            x < 0 && y > 0 -> 6
            x < 0 && y == 0 -> 7
            x < 0 && y < 0 -> 8
            else -> 0
        }
    }

    fun zeroReportFor(reportId: Int): ByteArray? = when (reportId) {
        REPORT_ID_KEYBOARD -> ByteArray(KEYBOARD_REPORT_BYTES)
        REPORT_ID_MOUSE -> ByteArray(MOUSE_REPORT_BYTES)
        REPORT_ID_CONSUMER -> ByteArray(CONSUMER_REPORT_BYTES)
        REPORT_ID_GAMEPAD -> ByteArray(GAMEPAD_REPORT_BYTES)
        REPORT_ID_BATTERY -> byteArrayOf(100)
        else -> null
    }

    private fun clampSignedAxis(value: Int): Byte =
        value.coerceIn(PointerMath.MIN_AXIS_DELTA, PointerMath.MAX_AXIS_DELTA).toByte()

    private fun floatStickToSignedByte(value: Float): Byte {
        if (!value.isFinite()) return 0
        return (value.coerceIn(-1f, 1f) * 127f).roundToInt().coerceIn(-127, 127).toByte()
    }

    private fun floatTriggerToUnsignedByte(value: Float): Byte {
        if (!value.isFinite()) return 0
        return (value.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255).toByte()
    }

    private fun bytes(vararg values: Int): ByteArray =
        ByteArray(values.size) { index -> values[index].toByte() }

    private fun concat(vararg arrays: ByteArray): ByteArray {
        val total = arrays.sumOf { it.size }
        val result = ByteArray(total)
        var offset = 0
        for (array in arrays) {
            array.copyInto(result, destinationOffset = offset)
            offset += array.size
        }
        return result
    }
}

package dev.flippad.domain

enum class ConsumerControl(val usageId: Int, val label: String) {
    MUTE(0x00E2, "Mute"),
    VOLUME_DOWN(0x00EA, "Vol -"),
    VOLUME_UP(0x00E9, "Vol +"),
    PREV_TRACK(0x00B6, "Prev"),
    PLAY_PAUSE(0x00CD, "Play/Pause"),
    NEXT_TRACK(0x00B5, "Next"),
    BRIGHTNESS_DOWN(0x0070, "Bright -"),
    BRIGHTNESS_UP(0x006F, "Bright +"),
    SLEEP(0x0032, "Sleep"),
    CALC(0x0192, "Calc"),
    BROWSER_HOME(0x0223, "Home"),
    SEARCH(0x0221, "Search");

    companion object {
        private val byUsageId = entries.associateBy { it.usageId }

        fun fromUsageId(usageId: Int): ConsumerControl? = byUsageId[usageId]
    }
}

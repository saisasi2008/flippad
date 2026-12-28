package dev.flippad.domain

import java.util.Locale

/**
 * Context-aware per-app macro profiles that auto-switch when the Windows companion
 * reports the active foreground process via live telemetry (`app` field).
 */
data class AppMacroProfile(
    val id: String,
    val label: String,
    val processNames: Set<String>,
    val macros: List<MacroPreset>,
)

object PerAppMacroProfiles {

    val profiles: List<AppMacroProfile> = listOf(
        AppMacroProfile(
            id = "vscode",
            label = "VS CODE",
            processNames = setOf("code", "code - insiders", "cursor", "windsurf"),
            macros = listOf(
                MacroPreset("ctx_vsc_cmd", "Command Palette", "{Ctrl+Shift+P}", isBuiltIn = true),
                MacroPreset("ctx_vsc_term", "Toggle Terminal", "{Ctrl+`}", isBuiltIn = true),
                MacroPreset("ctx_vsc_find", "Quick Open", "{Ctrl+P}", isBuiltIn = true),
                MacroPreset("ctx_vsc_fmt", "Format Doc", "{Shift+Alt+F}", isBuiltIn = true),
                MacroPreset("ctx_vsc_save", "Save All", "{Ctrl+K}{S}", isBuiltIn = true),
                MacroPreset("ctx_vsc_run", "Run / Debug", "{F5}", isBuiltIn = true),
            ),
        ),
        AppMacroProfile(
            id = "browser",
            label = "BROWSER",
            processNames = setOf("chrome", "msedge", "firefox", "brave", "opera", "arc"),
            macros = listOf(
                MacroPreset("ctx_br_new", "New Tab", "{Ctrl+T}", isBuiltIn = true),
                MacroPreset("ctx_br_close", "Close Tab", "{Ctrl+W}", isBuiltIn = true),
                MacroPreset("ctx_br_reopen", "Reopen Tab", "{Ctrl+Shift+T}", isBuiltIn = true),
                MacroPreset("ctx_br_next", "Next Tab", "{Ctrl+Tab}", isBuiltIn = true),
                MacroPreset("ctx_br_addr", "Address Bar", "{Ctrl+L}", isBuiltIn = true),
                MacroPreset("ctx_br_dev", "DevTools", "{Ctrl+Shift+I}", isBuiltIn = true),
            ),
        ),
        AppMacroProfile(
            id = "presenter",
            label = "SLIDES",
            processNames = setOf("powerpnt", "soffice.bin"),
            macros = listOf(
                MacroPreset("ctx_ppt_start", "Start Slides", "{F5}", isBuiltIn = true),
                MacroPreset("ctx_ppt_cur", "From Current", "{Shift+F5}", isBuiltIn = true),
                MacroPreset("ctx_ppt_prev", "Prev Slide", "{Left}", isBuiltIn = true),
                MacroPreset("ctx_ppt_next", "Next Slide", "{Right}", isBuiltIn = true),
                MacroPreset("ctx_ppt_blank", "Black Screen", "{B}", isBuiltIn = true),
                MacroPreset("ctx_ppt_end", "End Show", "{Esc}", isBuiltIn = true),
            ),
        ),
        AppMacroProfile(
            id = "media",
            label = "MEDIA",
            processNames = setOf("vlc", "spotify", "mpv", "wmplayer"),
            macros = listOf(
                MacroPreset("ctx_med_play", "Play / Pause", "{PLAY_PAUSE}", isBuiltIn = true),
                MacroPreset("ctx_med_prev", "Prev Track", "{PREV_TRACK}", isBuiltIn = true),
                MacroPreset("ctx_med_next", "Next Track", "{NEXT_TRACK}", isBuiltIn = true),
                MacroPreset("ctx_med_fs", "Fullscreen", "{F}", isBuiltIn = true),
                MacroPreset("ctx_med_mute", "Mute", "{MUTE}", isBuiltIn = true),
                MacroPreset("ctx_med_vup", "Vol +", "{VOL_UP}", isBuiltIn = true),
            ),
        ),
    )

    fun matchForProcess(processName: String?): AppMacroProfile? {
        val norm = processName?.trim()?.lowercase(Locale.ROOT)?.removeSuffix(".exe") ?: return null
        if (norm.isEmpty()) return null
        return profiles.firstOrNull { norm in it.processNames }
    }
}

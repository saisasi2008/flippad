package dev.flippad.data

import org.json.JSONArray
import org.json.JSONObject

enum class GamepadControlId(val label: String) {
    DPAD("D-PAD"),
    LEFT_STICK("L-STICK"),
    RIGHT_STICK("R-STICK"),
    LEFT_TRACKPAD("L-PAD"),
    RIGHT_TRACKPAD("R-PAD"),
    ABXY("ABXY"),
    L1("L1"),
    L2("L2"),
    R1("R1"),
    R2("R2"),
    L4("L4"),
    L5("L5"),
    R4("R4"),
    R5("R5"),
    BACK("VIEW"),
    HOME("STEAM"),
    START("MENU"),
    QUICK_MENU("•••"),
}

enum class TrackpadMode(val label: String) {
    MOUSE_LOOK("MOUSE"),
    SCROLL("SCROLL"),
    RIGHT_STICK("RS"),
    DPAD("DPAD"),
}

enum class ControlRemapKind(val label: String) {
    DEFAULT("Default"),
    GAMEPAD_BTN("Gamepad"),
    KEY_COMBO("Key"),
    MOUSE_BTN("Mouse"),
}

data class ControlRemap(
    val kind: ControlRemapKind = ControlRemapKind.DEFAULT,
    val value: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("kind", kind.name)
        put("value", value)
    }

    companion object {
        fun fromJson(obj: JSONObject?): ControlRemap {
            if (obj == null) return ControlRemap()
            val kind = enumOrDefault(obj.optString("kind"), ControlRemapKind.DEFAULT)
            val value = obj.optString("value", "").take(MAX_REMAP_VALUE_LEN)
            return ControlRemap(kind = kind, value = value)
        }

        const val MAX_REMAP_VALUE_LEN: Int = 128
    }
}

/**
 * Per-control freeform configuration inside a [GamepadLayoutConfig].
 *
 * [x] and [y] are normalized center coordinates in `0f..1f`.
 * [scale] is clamped to `0.5f..2.0f`.
 * [opacity] is clamped to `0.2f..1.0f`.
 */
data class GamepadControlConfig(
    val id: GamepadControlId,
    val x: Float,
    val y: Float,
    val scale: Float = 1f,
    val opacity: Float = 1f,
    val visible: Boolean = true,
    val trackpadMode: TrackpadMode = TrackpadMode.MOUSE_LOOK,
    val remap: ControlRemap = ControlRemap(),
) {
    fun sanitized(): GamepadControlConfig = copy(
        x = finiteOr(x, 0.5f).coerceIn(MIN_POS, MAX_POS),
        y = finiteOr(y, 0.5f).coerceIn(MIN_POS, MAX_POS),
        scale = finiteOr(scale, 1f).coerceIn(MIN_SCALE, MAX_SCALE),
        opacity = finiteOr(opacity, 1f).coerceIn(MIN_OPACITY, MAX_OPACITY),
    )

    fun toJson(): JSONObject {
        val c = sanitized()
        return JSONObject().apply {
            put("id", c.id.name)
            put("x", c.x.toDouble())
            put("y", c.y.toDouble())
            put("scale", c.scale.toDouble())
            put("opacity", c.opacity.toDouble())
            put("visible", c.visible)
            put("trackpadMode", c.trackpadMode.name)
            put("remap", c.remap.toJson())
        }
    }

    companion object {
        const val MIN_POS: Float = 0f
        const val MAX_POS: Float = 1f
        const val MIN_SCALE: Float = 0.5f
        const val MAX_SCALE: Float = 2.0f
        const val MIN_OPACITY: Float = 0.2f
        const val MAX_OPACITY: Float = 1.0f

        fun fromJson(obj: JSONObject): GamepadControlConfig? {
            val rawId = obj.optString("id", "")
            val id = try {
                enumValueOf<GamepadControlId>(rawId)
            } catch (_: IllegalArgumentException) {
                return null
            }
            val defaultMode = if (id == GamepadControlId.LEFT_TRACKPAD) {
                TrackpadMode.DPAD
            } else {
                TrackpadMode.MOUSE_LOOK
            }
            return GamepadControlConfig(
                id = id,
                x = obj.optDouble("x", 0.5).toFloat(),
                y = obj.optDouble("y", 0.5).toFloat(),
                scale = obj.optDouble("scale", 1.0).toFloat(),
                opacity = obj.optDouble("opacity", 1.0).toFloat(),
                visible = obj.optBoolean("visible", true),
                trackpadMode = enumOrDefault(obj.optString("trackpadMode"), defaultMode),
                remap = ControlRemap.fromJson(obj.optJSONObject("remap")),
            ).sanitized()
        }
    }
}

data class GamepadLayoutConfig(
    val id: String,
    val name: String,
    val isLandscape: Boolean,
    val controls: List<GamepadControlConfig>,
    val snapToGrid: Boolean = true,
    val gridSize: Float = 0.05f,
    val globalOpacity: Float = 1f,
) {
    fun sanitized(): GamepadLayoutConfig {
        val deduped = LinkedHashMap<GamepadControlId, GamepadControlConfig>(controls.size)
        for (c in controls) {
            deduped[c.id] = c.sanitized()
        }
        return copy(
            id = id.trim().take(MAX_ID_LEN).ifEmpty { "custom" },
            name = name.trim().take(MAX_NAME_LEN).ifEmpty { "Custom" },
            controls = deduped.values.toList(),
            gridSize = finiteOr(gridSize, 0.05f).coerceIn(MIN_GRID_SIZE, MAX_GRID_SIZE),
            globalOpacity = finiteOr(globalOpacity, 1f).coerceIn(
                GamepadControlConfig.MIN_OPACITY,
                GamepadControlConfig.MAX_OPACITY,
            ),
        )
    }

    fun control(id: GamepadControlId): GamepadControlConfig? =
        controls.firstOrNull { it.id == id }

    fun withMissingControls(fallback: GamepadLayoutConfig): GamepadLayoutConfig {
        val present = controls.mapTo(HashSet()) { it.id }
        val extras = fallback.controls.filterNot { it.id in present }.map { it.copy(visible = false) }
        return if (extras.isEmpty()) this else copy(controls = controls + extras)
    }

    fun toJson(): JSONObject {
        val clean = sanitized()
        return JSONObject().apply {
            put("id", clean.id)
            put("name", clean.name)
            put("isLandscape", clean.isLandscape)
            put("snapToGrid", clean.snapToGrid)
            put("gridSize", clean.gridSize.toDouble())
            put("globalOpacity", clean.globalOpacity.toDouble())
            val arr = JSONArray()
            for (c in clean.controls) arr.put(c.toJson())
            put("controls", arr)
        }
    }

    fun toJsonString(indent: Int = 0): String =
        if (indent > 0) toJson().toString(indent) else toJson().toString()

    companion object {
        const val MIN_GRID_SIZE: Float = 0.01f
        const val MAX_GRID_SIZE: Float = 0.25f
        const val MAX_ID_LEN: Int = 64
        const val MAX_NAME_LEN: Int = 64

        fun fromJson(obj: JSONObject): GamepadLayoutConfig {
            val isLandscape = obj.optBoolean("isLandscape", false)
            val id = obj.optString("id", "custom").trim().ifEmpty { "custom" }
            val name = obj.optString("name", "Custom").trim().ifEmpty { "Custom" }
            val arr = obj.optJSONArray("controls")
            val parsed = ArrayList<GamepadControlConfig>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    GamepadControlConfig.fromJson(item)?.let(parsed::add)
                }
            }
            return GamepadLayoutConfig(
                id = id,
                name = name,
                isLandscape = isLandscape,
                controls = parsed,
                snapToGrid = obj.optBoolean("snapToGrid", true),
                gridSize = obj.optDouble("gridSize", 0.05).toFloat(),
                globalOpacity = obj.optDouble("globalOpacity", 1.0).toFloat(),
            ).sanitized()
        }

        fun fromJsonString(raw: String): GamepadLayoutConfig = fromJson(JSONObject(raw))
    }
}

/**
 * Built-in gamepad layout presets tuned for zero overlap on compact 360dp phones
 * portrait (`360x580dp` canvas) and landscape (`740x316dp` canvas).
 */
object GamepadLayoutPresets {
    const val PORTRAIT_REF_WIDTH_DP: Float = 360f
    const val PORTRAIT_REF_HEIGHT_DP: Float = 580f
    const val LANDSCAPE_REF_WIDTH_DP: Float = 740f
    const val LANDSCAPE_REF_HEIGHT_DP: Float = 316f

    /**
     * Nominal unscaled bounding-box dimensions (widthDp, heightDp) for each control,
     * shared by layout overlap tests and editor selection frames.
     */
    fun nominalSizeDp(id: GamepadControlId, landscape: Boolean): Pair<Float, Float> = if (landscape) {
        when (id) {
            GamepadControlId.DPAD -> 108f to 108f
            GamepadControlId.ABXY -> 112f to 112f
            GamepadControlId.LEFT_STICK, GamepadControlId.RIGHT_STICK -> 94f to 94f
            GamepadControlId.LEFT_TRACKPAD, GamepadControlId.RIGHT_TRACKPAD -> 104f to 104f
            GamepadControlId.L2, GamepadControlId.R2 -> 84f to 36f
            GamepadControlId.L1, GamepadControlId.R1 -> 76f to 34f
            GamepadControlId.L4, GamepadControlId.L5, GamepadControlId.R4, GamepadControlId.R5 -> 68f to 32f
            GamepadControlId.BACK, GamepadControlId.START -> 48f to 30f
            GamepadControlId.HOME -> 44f to 36f
            GamepadControlId.QUICK_MENU -> 42f to 30f
        }
    } else {
        when (id) {
            GamepadControlId.DPAD -> 120f to 120f
            GamepadControlId.ABXY -> 120f to 120f
            GamepadControlId.LEFT_STICK, GamepadControlId.RIGHT_STICK -> 102f to 102f
            GamepadControlId.LEFT_TRACKPAD, GamepadControlId.RIGHT_TRACKPAD -> 116f to 116f
            GamepadControlId.L2, GamepadControlId.R2 -> 78f to 34f
            GamepadControlId.L1, GamepadControlId.R1 -> 66f to 32f
            GamepadControlId.L4, GamepadControlId.L5, GamepadControlId.R4, GamepadControlId.R5 -> 74f to 34f
            GamepadControlId.BACK, GamepadControlId.START -> 62f to 30f
            GamepadControlId.HOME -> 66f to 36f
            GamepadControlId.QUICK_MENU -> 54f to 30f
        }
    }

    fun defaultFor(preset: GamepadLayoutPreset, landscape: Boolean): GamepadLayoutConfig = when (preset) {
        GamepadLayoutPreset.STEAM -> if (landscape) steamLandscape() else steamPortrait()
        GamepadLayoutPreset.STANDARD -> if (landscape) standardLandscape() else standardPortrait()
        GamepadLayoutPreset.RACING -> if (landscape) racingLandscape() else racingPortrait()
        GamepadLayoutPreset.FPS -> if (landscape) fpsLandscape() else fpsPortrait()
        GamepadLayoutPreset.MINIMAL -> if (landscape) minimalLandscape() else minimalPortrait()
        GamepadLayoutPreset.CUSTOM -> if (landscape) steamLandscape(id = "custom", name = "Custom") else steamPortrait(id = "custom", name = "Custom")
    }

    fun allBuiltIns(landscape: Boolean): List<GamepadLayoutConfig> = listOf(
        defaultFor(GamepadLayoutPreset.STEAM, landscape),
        defaultFor(GamepadLayoutPreset.STANDARD, landscape),
        defaultFor(GamepadLayoutPreset.RACING, landscape),
        defaultFor(GamepadLayoutPreset.FPS, landscape),
        defaultFor(GamepadLayoutPreset.MINIMAL, landscape),
    )

    /**
     * Mirrors controls left-to-right across `x = 0.5f` (strict horizontal reflection,
     * guaranteeing zero newly introduced overlaps for any valid layout).
     */
    fun mirrorHorizontal(config: GamepadLayoutConfig): GamepadLayoutConfig =
        config.copy(
            controls = config.controls.map { ctrl ->
                ctrl.copy(x = 1f - ctrl.x).sanitized()
            },
        )

    private fun steamLandscape(id: String = "steam_land", name: String = "Steam Pad"): GamepadLayoutConfig =
        GamepadLayoutConfig(
            id = id,
            name = name,
            isLandscape = true,
            controls = listOf(
                // Top shoulders & system strip
                GamepadControlConfig(GamepadControlId.L2, x = 0.09f, y = 0.10f),
                GamepadControlConfig(GamepadControlId.L1, x = 0.22f, y = 0.10f),
                GamepadControlConfig(GamepadControlId.BACK, x = 0.35f, y = 0.10f),
                GamepadControlConfig(GamepadControlId.HOME, x = 0.46f, y = 0.10f),
                GamepadControlConfig(GamepadControlId.START, x = 0.56f, y = 0.10f),
                GamepadControlConfig(GamepadControlId.QUICK_MENU, x = 0.66f, y = 0.10f),
                GamepadControlConfig(GamepadControlId.R1, x = 0.78f, y = 0.10f),
                GamepadControlConfig(GamepadControlId.R2, x = 0.91f, y = 0.10f),
                // Upper outer D-Pad / ABXY & mid-inner sticks
                GamepadControlConfig(GamepadControlId.DPAD, x = 0.11f, y = 0.43f),
                GamepadControlConfig(GamepadControlId.LEFT_STICK, x = 0.28f, y = 0.38f),
                GamepadControlConfig(GamepadControlId.RIGHT_STICK, x = 0.72f, y = 0.38f),
                GamepadControlConfig(GamepadControlId.ABXY, x = 0.89f, y = 0.43f),
                // Signature dual grooved Steam trackpads
                GamepadControlConfig(GamepadControlId.LEFT_TRACKPAD, x = 0.36f, y = 0.76f, trackpadMode = TrackpadMode.DPAD),
                GamepadControlConfig(GamepadControlId.RIGHT_TRACKPAD, x = 0.64f, y = 0.76f, trackpadMode = TrackpadMode.MOUSE_LOOK),
                // Back grip paddles
                GamepadControlConfig(GamepadControlId.L4, x = 0.09f, y = 0.73f, remap = ControlRemap(ControlRemapKind.KEY_COMBO, "Space")),
                GamepadControlConfig(GamepadControlId.L5, x = 0.17f, y = 0.88f, remap = ControlRemap(ControlRemapKind.KEY_COMBO, "Shift")),
                GamepadControlConfig(GamepadControlId.R4, x = 0.91f, y = 0.73f, remap = ControlRemap(ControlRemapKind.KEY_COMBO, "E")),
                GamepadControlConfig(GamepadControlId.R5, x = 0.83f, y = 0.88f, remap = ControlRemap(ControlRemapKind.KEY_COMBO, "R")),
            ),
        )

    private fun steamPortrait(id: String = "steam_port", name: String = "Steam Pad"): GamepadLayoutConfig =
        GamepadLayoutConfig(
            id = id,
            name = name,
            isLandscape = false,
            controls = listOf(
                // Shoulders
                GamepadControlConfig(GamepadControlId.L2, x = 0.14f, y = 0.06f),
                GamepadControlConfig(GamepadControlId.L1, x = 0.36f, y = 0.06f),
                GamepadControlConfig(GamepadControlId.R1, x = 0.64f, y = 0.06f),
                GamepadControlConfig(GamepadControlId.R2, x = 0.86f, y = 0.06f),
                // Center system strip
                GamepadControlConfig(GamepadControlId.BACK, x = 0.16f, y = 0.145f),
                GamepadControlConfig(GamepadControlId.HOME, x = 0.40f, y = 0.145f),
                GamepadControlConfig(GamepadControlId.START, x = 0.64f, y = 0.145f),
                GamepadControlConfig(GamepadControlId.QUICK_MENU, x = 0.86f, y = 0.145f),
                // D-Pad & ABXY
                GamepadControlConfig(GamepadControlId.DPAD, x = 0.24f, y = 0.30f),
                GamepadControlConfig(GamepadControlId.ABXY, x = 0.76f, y = 0.30f),
                // Dual analog sticks
                GamepadControlConfig(GamepadControlId.LEFT_STICK, x = 0.24f, y = 0.51f),
                GamepadControlConfig(GamepadControlId.RIGHT_STICK, x = 0.76f, y = 0.51f),
                // Dual grooved Steam trackpads
                GamepadControlConfig(GamepadControlId.LEFT_TRACKPAD, x = 0.25f, y = 0.725f, trackpadMode = TrackpadMode.DPAD),
                GamepadControlConfig(GamepadControlId.RIGHT_TRACKPAD, x = 0.75f, y = 0.725f, trackpadMode = TrackpadMode.MOUSE_LOOK),
                // Bottom grip paddles
                GamepadControlConfig(GamepadControlId.L4, x = 0.14f, y = 0.905f, remap = ControlRemap(ControlRemapKind.KEY_COMBO, "Space")),
                GamepadControlConfig(GamepadControlId.L5, x = 0.37f, y = 0.905f, remap = ControlRemap(ControlRemapKind.KEY_COMBO, "Shift")),
                GamepadControlConfig(GamepadControlId.R4, x = 0.63f, y = 0.905f, remap = ControlRemap(ControlRemapKind.KEY_COMBO, "E")),
                GamepadControlConfig(GamepadControlId.R5, x = 0.86f, y = 0.905f, remap = ControlRemap(ControlRemapKind.KEY_COMBO, "R")),
            ),
        )

    private fun standardLandscape(): GamepadLayoutConfig =
        hideIds(
            steamLandscape(id = "std_land", name = "Standard"),
            setOf(
                GamepadControlId.LEFT_TRACKPAD,
                GamepadControlId.RIGHT_TRACKPAD,
                GamepadControlId.L4,
                GamepadControlId.L5,
                GamepadControlId.R4,
                GamepadControlId.R5,
            ),
        ).let { cfg ->
            cfg.copy(controls = cfg.controls.map { c ->
                when (c.id) {
                    GamepadControlId.LEFT_STICK -> c.copy(x = 0.29f, y = 0.70f, scale = 1.05f)
                    GamepadControlId.RIGHT_STICK -> c.copy(x = 0.71f, y = 0.70f, scale = 1.05f)
                    else -> c
                }
            })
        }

    private fun standardPortrait(): GamepadLayoutConfig =
        hideIds(
            steamPortrait(id = "std_port", name = "Standard"),
            setOf(
                GamepadControlId.LEFT_TRACKPAD,
                GamepadControlId.RIGHT_TRACKPAD,
                GamepadControlId.L4,
                GamepadControlId.L5,
                GamepadControlId.R4,
                GamepadControlId.R5,
            ),
        ).let { cfg ->
            cfg.copy(controls = cfg.controls.map { c ->
                when (c.id) {
                    GamepadControlId.DPAD -> c.copy(y = 0.36f, scale = 1.05f)
                    GamepadControlId.ABXY -> c.copy(y = 0.36f, scale = 1.05f)
                    GamepadControlId.LEFT_STICK -> c.copy(y = 0.67f, scale = 1.15f)
                    GamepadControlId.RIGHT_STICK -> c.copy(y = 0.67f, scale = 1.15f)
                    else -> c
                }
            })
        }

    private fun racingLandscape(): GamepadLayoutConfig =
        hideIds(
            steamLandscape(id = "race_land", name = "Racing"),
            setOf(
                GamepadControlId.RIGHT_STICK,
                GamepadControlId.LEFT_TRACKPAD,
                GamepadControlId.RIGHT_TRACKPAD,
                GamepadControlId.L5,
                GamepadControlId.R5,
            ),
        ).let { cfg ->
            cfg.copy(controls = cfg.controls.map { c ->
                when (c.id) {
                    GamepadControlId.L2 -> c.copy(x = 0.14f, y = 0.78f, scale = 1.35f)
                    GamepadControlId.R2 -> c.copy(x = 0.86f, y = 0.78f, scale = 1.35f)
                    GamepadControlId.L4 -> c.copy(x = 0.38f, y = 0.78f)
                    GamepadControlId.R4 -> c.copy(x = 0.62f, y = 0.78f)
                    GamepadControlId.LEFT_STICK -> c.copy(x = 0.28f, y = 0.43f, scale = 1.15f)
                    GamepadControlId.DPAD -> c.copy(x = 0.10f, y = 0.43f, scale = 0.9f)
                    GamepadControlId.ABXY -> c.copy(x = 0.86f, y = 0.40f)
                    else -> c
                }
            })
        }

    private fun racingPortrait(): GamepadLayoutConfig =
        hideIds(
            steamPortrait(id = "race_port", name = "Racing"),
            setOf(
                GamepadControlId.RIGHT_STICK,
                GamepadControlId.LEFT_TRACKPAD,
                GamepadControlId.RIGHT_TRACKPAD,
                GamepadControlId.L5,
                GamepadControlId.R5,
            ),
        ).let { cfg ->
            cfg.copy(controls = cfg.controls.map { c ->
                when (c.id) {
                    GamepadControlId.L2 -> c.copy(x = 0.22f, y = 0.82f, scale = 1.35f)
                    GamepadControlId.R2 -> c.copy(x = 0.78f, y = 0.82f, scale = 1.35f)
                    GamepadControlId.LEFT_STICK -> c.copy(x = 0.25f, y = 0.54f, scale = 1.1f)
                    else -> c
                }
            })
        }

    private fun fpsLandscape(): GamepadLayoutConfig =
        hideIds(
            steamLandscape(id = "fps_land", name = "FPS"),
            setOf(
                GamepadControlId.LEFT_TRACKPAD,
                GamepadControlId.RIGHT_STICK,
                GamepadControlId.L5,
                GamepadControlId.R5,
            ),
        ).let { cfg ->
            cfg.copy(controls = cfg.controls.map { c ->
                when (c.id) {
                    GamepadControlId.LEFT_STICK -> c.copy(x = 0.23f, y = 0.60f, scale = 1.05f)
                    GamepadControlId.RIGHT_TRACKPAD -> c.copy(x = 0.68f, y = 0.60f, scale = 1.30f, trackpadMode = TrackpadMode.MOUSE_LOOK)
                    GamepadControlId.DPAD -> c.copy(x = 0.08f, y = 0.31f, scale = 0.72f)
                    GamepadControlId.ABXY -> c.copy(x = 0.90f, y = 0.43f, scale = 0.95f)
                    else -> c
                }
            })
        }

    private fun fpsPortrait(): GamepadLayoutConfig =
        hideIds(
            steamPortrait(id = "fps_port", name = "FPS"),
            setOf(
                GamepadControlId.LEFT_TRACKPAD,
                GamepadControlId.RIGHT_STICK,
                GamepadControlId.L5,
                GamepadControlId.R5,
            ),
        ).let { cfg ->
            cfg.copy(controls = cfg.controls.map { c ->
                when (c.id) {
                    GamepadControlId.LEFT_STICK -> c.copy(x = 0.24f, y = 0.62f, scale = 1.10f)
                    GamepadControlId.RIGHT_TRACKPAD -> c.copy(x = 0.72f, y = 0.62f, scale = 1.25f, trackpadMode = TrackpadMode.MOUSE_LOOK)
                    else -> c
                }
            })
        }

    private fun minimalLandscape(): GamepadLayoutConfig =
        hideIds(
            steamLandscape(id = "min_land", name = "Minimal"),
            setOf(
                GamepadControlId.LEFT_STICK,
                GamepadControlId.RIGHT_STICK,
                GamepadControlId.LEFT_TRACKPAD,
                GamepadControlId.RIGHT_TRACKPAD,
                GamepadControlId.L1,
                GamepadControlId.L2,
                GamepadControlId.R1,
                GamepadControlId.R2,
                GamepadControlId.L4,
                GamepadControlId.L5,
                GamepadControlId.R4,
                GamepadControlId.R5,
                GamepadControlId.HOME,
            ),
        ).let { cfg ->
            cfg.copy(controls = cfg.controls.map { c ->
                when (c.id) {
                    GamepadControlId.DPAD -> c.copy(x = 0.19f, y = 0.56f, scale = 1.25f)
                    GamepadControlId.ABXY -> c.copy(x = 0.81f, y = 0.56f, scale = 1.25f)
                    else -> c
                }
            })
        }

    private fun minimalPortrait(): GamepadLayoutConfig =
        hideIds(
            steamPortrait(id = "min_port", name = "Minimal"),
            setOf(
                GamepadControlId.LEFT_STICK,
                GamepadControlId.RIGHT_STICK,
                GamepadControlId.LEFT_TRACKPAD,
                GamepadControlId.RIGHT_TRACKPAD,
                GamepadControlId.L1,
                GamepadControlId.L2,
                GamepadControlId.R1,
                GamepadControlId.R2,
                GamepadControlId.L4,
                GamepadControlId.L5,
                GamepadControlId.R4,
                GamepadControlId.R5,
                GamepadControlId.HOME,
            ),
        ).let { cfg ->
            cfg.copy(controls = cfg.controls.map { c ->
                when (c.id) {
                    GamepadControlId.DPAD -> c.copy(x = 0.25f, y = 0.56f, scale = 1.15f)
                    GamepadControlId.ABXY -> c.copy(x = 0.75f, y = 0.56f, scale = 1.15f)
                    else -> c
                }
            })
        }

    private fun hideIds(config: GamepadLayoutConfig, hidden: Set<GamepadControlId>): GamepadLayoutConfig =
        config.copy(controls = config.controls.map { c ->
            if (c.id in hidden) c.copy(visible = false) else c
        })
}

private fun finiteOr(v: Float, fallback: Float): Float = if (v.isFinite()) v else fallback

private inline fun <reified T : Enum<T>> enumOrDefault(raw: String?, fallback: T): T {
    if (raw.isNullOrBlank()) return fallback
    return try {
        enumValueOf<T>(raw)
    } catch (_: IllegalArgumentException) {
        fallback
    }
}

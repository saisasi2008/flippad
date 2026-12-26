package dev.flippad.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GamepadLayoutModelsTest {

    @Test
    fun steamIsDefaultPresetAndAllBuiltInsExist() {
        assertEquals(GamepadLayoutPreset.STEAM, FlipPadSettings().gamepadLayoutPreset)
        assertEquals(5, GamepadLayoutPresets.allBuiltIns(landscape = true).size)
        assertEquals(5, GamepadLayoutPresets.allBuiltIns(landscape = false).size)
        assertEquals(
            GamepadControlId.entries.toSet(),
            GamepadLayoutPresets.defaultFor(GamepadLayoutPreset.STEAM, landscape = true)
                .controls.map { it.id }.toSet(),
        )
        assertEquals(
            GamepadControlId.entries.toSet(),
            GamepadLayoutPresets.defaultFor(GamepadLayoutPreset.STEAM, landscape = false)
                .controls.map { it.id }.toSet(),
        )
    }

    @Test
    fun jsonRoundTripPreservesAllFields() {
        val original = GamepadLayoutConfig(
            id = "my_deck",
            name = "My Steam Deck",
            isLandscape = true,
            snapToGrid = false,
            gridSize = 0.04f,
            globalOpacity = 0.85f,
            controls = listOf(
                GamepadControlConfig(
                    id = GamepadControlId.RIGHT_TRACKPAD,
                    x = 0.65f,
                    y = 0.72f,
                    scale = 1.25f,
                    opacity = 0.9f,
                    visible = true,
                    trackpadMode = TrackpadMode.SCROLL,
                    remap = ControlRemap(ControlRemapKind.DEFAULT, ""),
                ),
                GamepadControlConfig(
                    id = GamepadControlId.L4,
                    x = 0.12f,
                    y = 0.75f,
                    scale = 1.1f,
                    opacity = 0.8f,
                    visible = true,
                    remap = ControlRemap(ControlRemapKind.KEY_COMBO, "Ctrl+Shift+Esc"),
                ),
                GamepadControlConfig(
                    id = GamepadControlId.R5,
                    x = 0.88f,
                    y = 0.88f,
                    visible = false,
                    remap = ControlRemap(ControlRemapKind.MOUSE_BTN, "RMB"),
                ),
            ),
        )
        val decoded = GamepadLayoutConfig.fromJsonString(original.toJsonString())
        assertEquals(original, decoded)
    }

    @Test
    fun clampsOutOfRangeAndNonFiniteValues() {
        val dirty = GamepadLayoutConfig(
            id = "  ",
            name = "",
            isLandscape = false,
            gridSize = 9.0f,
            globalOpacity = 0.01f,
            controls = listOf(
                GamepadControlConfig(
                    id = GamepadControlId.LEFT_STICK,
                    x = -2f,
                    y = Float.NaN,
                    scale = 9f,
                    opacity = -0.5f,
                ),
                GamepadControlConfig(
                    id = GamepadControlId.RIGHT_STICK,
                    x = 3f,
                    y = Float.POSITIVE_INFINITY,
                    scale = 0.05f,
                    opacity = 5f,
                ),
            ),
        ).sanitized()

        assertEquals("custom", dirty.id)
        assertEquals("Custom", dirty.name)
        assertEquals(GamepadLayoutConfig.MAX_GRID_SIZE, dirty.gridSize, 1e-6f)
        assertEquals(GamepadControlConfig.MIN_OPACITY, dirty.globalOpacity, 1e-6f)

        val ls = dirty.control(GamepadControlId.LEFT_STICK)!!
        assertEquals(0f, ls.x, 1e-6f)
        assertEquals(0.5f, ls.y, 1e-6f)
        assertEquals(GamepadControlConfig.MAX_SCALE, ls.scale, 1e-6f)
        assertEquals(GamepadControlConfig.MIN_OPACITY, ls.opacity, 1e-6f)

        val rs = dirty.control(GamepadControlId.RIGHT_STICK)!!
        assertEquals(1f, rs.x, 1e-6f)
        assertEquals(0.5f, rs.y, 1e-6f)
        assertEquals(GamepadControlConfig.MIN_SCALE, rs.scale, 1e-6f)
        assertEquals(GamepadControlConfig.MAX_OPACITY, rs.opacity, 1e-6f)
    }

    @Test
    fun toleratesUnknownEnumsAndControlIds() {
        val json = JSONObject().apply {
            put("id", "future_v9")
            put("name", "Future Layout")
            put("isLandscape", true)
            put("controls", JSONArray().apply {
                put(JSONObject().apply {
                    put("id", "TELEPATHY_WHEEL")
                    put("x", 0.5)
                    put("y", 0.5)
                })
                put(JSONObject().apply {
                    put("id", "LEFT_TRACKPAD")
                    put("x", 0.35)
                    put("y", 0.75)
                    put("trackpadMode", "UNKNOWN_MODE")
                    put("remap", JSONObject().apply {
                        put("kind", "ALIEN_KIND")
                        put("value", "Z")
                    })
                })
            })
        }

        val decoded = GamepadLayoutConfig.fromJson(json)
        assertEquals(1, decoded.controls.size)
        val lp = decoded.control(GamepadControlId.LEFT_TRACKPAD)
        assertNotNull(lp)
        assertEquals(TrackpadMode.DPAD, lp!!.trackpadMode)
        assertEquals(ControlRemapKind.DEFAULT, lp.remap.kind)
        assertNull(GamepadControlConfig.fromJson(JSONObject().put("id", "NOPE")))
    }

    @Test
    fun steamLandscapeControlsStayInBoundsWithZeroOverlap() {
        val cfg = GamepadLayoutPresets.defaultFor(GamepadLayoutPreset.STEAM, landscape = true)
        assertNoOverlapAndInBounds(
            cfg,
            GamepadLayoutPresets.LANDSCAPE_REF_WIDTH_DP,
            GamepadLayoutPresets.LANDSCAPE_REF_HEIGHT_DP,
        )
        assertTrue(cfg.control(GamepadControlId.LEFT_TRACKPAD)!!.visible)
        assertTrue(cfg.control(GamepadControlId.RIGHT_TRACKPAD)!!.visible)
        assertEquals(TrackpadMode.MOUSE_LOOK, cfg.control(GamepadControlId.RIGHT_TRACKPAD)!!.trackpadMode)
        assertEquals(TrackpadMode.DPAD, cfg.control(GamepadControlId.LEFT_TRACKPAD)!!.trackpadMode)
        assertTrue(cfg.control(GamepadControlId.L4)!!.visible)
        assertTrue(cfg.control(GamepadControlId.R5)!!.visible)
        assertTrue(cfg.control(GamepadControlId.QUICK_MENU)!!.visible)
    }

    @Test
    fun steamPortraitControlsStayInBoundsWithZeroOverlap() {
        val cfg = GamepadLayoutPresets.defaultFor(GamepadLayoutPreset.STEAM, landscape = false)
        assertNoOverlapAndInBounds(
            cfg,
            GamepadLayoutPresets.PORTRAIT_REF_WIDTH_DP,
            GamepadLayoutPresets.PORTRAIT_REF_HEIGHT_DP,
        )
    }

    @Test
    fun allBuiltInPresetsStayInBoundsWithZeroOverlap() {
        for (landscape in listOf(false, true)) {
            val refW = if (landscape) GamepadLayoutPresets.LANDSCAPE_REF_WIDTH_DP else GamepadLayoutPresets.PORTRAIT_REF_WIDTH_DP
            val refH = if (landscape) GamepadLayoutPresets.LANDSCAPE_REF_HEIGHT_DP else GamepadLayoutPresets.PORTRAIT_REF_HEIGHT_DP
            for (cfg in GamepadLayoutPresets.allBuiltIns(landscape)) {
                assertNoOverlapAndInBounds(cfg, refW, refH)
            }
        }
    }

    @Test
    fun customPresetOverwriteAndResetFallback() {
        val base = GamepadLayoutPresets.defaultFor(GamepadLayoutPreset.STEAM, landscape = true)
        val moved = base.copy(
            id = "custom_slot",
            name = "Custom Slot",
            controls = base.controls.map {
                if (it.id == GamepadControlId.L4) it.copy(x = 0.08f, y = 0.70f, scale = 1.2f) else it
            },
        )
        // Overwrite by same id via sanitized list replacement semantics
        val list = mutableListOf(moved)
        val overwritten = moved.copy(name = "Custom Slot v2", globalOpacity = 0.75f)
        val idx = list.indexOfFirst { it.id == overwritten.id }
        list[idx] = overwritten
        assertEquals(1, list.size)
        assertEquals("Custom Slot v2", list[0].name)
        assertEquals(0.75f, list[0].globalOpacity, 1e-6f)

        // Reset restores original STEAM coordinates
        val reset = GamepadLayoutPresets.defaultFor(GamepadLayoutPreset.STEAM, landscape = true)
        assertEquals(0.09f, reset.control(GamepadControlId.L4)!!.x, 1e-6f)
        assertEquals(1.0f, reset.control(GamepadControlId.L4)!!.scale, 1e-6f)
    }

    @Test
    fun mirrorHorizontalSwapsSymmetricControlsAndPreservesInBounds() {
        val orig = GamepadLayoutPresets.defaultFor(GamepadLayoutPreset.STEAM, landscape = true)
        val mirrored = GamepadLayoutPresets.mirrorHorizontal(orig)
        assertEquals(
            orig.control(GamepadControlId.DPAD)!!.x,
            mirrored.control(GamepadControlId.ABXY)!!.x,
            1e-6f,
        )
        assertEquals(
            orig.control(GamepadControlId.L4)!!.x,
            mirrored.control(GamepadControlId.R4)!!.x,
            1e-6f,
        )
        assertEquals(
            orig.control(GamepadControlId.LEFT_TRACKPAD)!!.x,
            mirrored.control(GamepadControlId.RIGHT_TRACKPAD)!!.x,
            1e-6f,
        )
        assertNoOverlapAndInBounds(
            mirrored,
            GamepadLayoutPresets.LANDSCAPE_REF_WIDTH_DP,
            GamepadLayoutPresets.LANDSCAPE_REF_HEIGHT_DP,
        )
    }

    @Test
    fun withMissingControlsAppendsHiddenDefaultsWithoutOverwriting() {
        val fallback = GamepadLayoutPresets.defaultFor(GamepadLayoutPreset.STEAM, landscape = true)
        val partial = fallback.copy(controls = fallback.controls.take(2))
        val merged = partial.withMissingControls(fallback)
        assertEquals(GamepadControlId.entries.size, merged.controls.size)
        assertTrue(merged.controls[0].visible)
        assertFalse(merged.controls[2].visible)
    }

    private fun assertNoOverlapAndInBounds(
        cfg: GamepadLayoutConfig,
        refW: Float,
        refH: Float,
    ) {
        val visible = cfg.controls.filter { it.visible }
        val boxes = visible.map { c ->
            val (wDp, hDp) = GamepadLayoutPresets.nominalSizeDp(c.id, cfg.isLandscape)
            val halfW = (wDp * c.scale) / (2f * refW)
            val halfH = (hDp * c.scale) / (2f * refH)
            val left = c.x - halfW
            val right = c.x + halfW
            val top = c.y - halfH
            val bottom = c.y + halfH
            assertTrue("${c.id} left out of bounds: $left", left >= 0f)
            assertTrue("${c.id} right out of bounds: $right", right <= 1f)
            assertTrue("${c.id} top out of bounds: $top", top >= 0f)
            assertTrue("${c.id} bottom out of bounds: $bottom", bottom <= 1f)
            Quad(c.id, left, top, right, bottom)
        }
        for (i in boxes.indices) {
            for (j in i + 1 until boxes.size) {
                val a = boxes[i]
                val b = boxes[j]
                val overlapsX = a.left < b.right && a.right > b.left
                val overlapsY = a.top < b.bottom && a.bottom > b.top
                assertFalse(
                    "Overlap between ${a.id} and ${b.id} in ${cfg.id}: $a vs $b",
                    overlapsX && overlapsY,
                )
            }
        }
    }

    private data class Quad(
        val id: GamepadControlId,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    )
}

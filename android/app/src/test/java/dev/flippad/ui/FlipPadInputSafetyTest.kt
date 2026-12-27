package dev.flippad.ui

import dev.flippad.data.FlipPadSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests covering OLED dim input gating and serialized IME replace ordering
 * extracted as top-level helpers in FlipPadViewModel.kt.
 */
class FlipPadInputSafetyTest {

    @Test
    fun oledDimBlocksAllActiveInputsWhenEnabled() {
        val dimmed = FlipPadSettings(oledDimMode = true)
        val awake = FlipPadSettings(oledDimMode = false)
        assertTrue(shouldBlockInputForOledDim(dimmed.oledDimMode))
        assertFalse(shouldBlockInputForOledDim(awake.oledDimMode))
    }

    @Test
    fun imeReplaceStepsExecuteBackspacesStrictlyBeforeInsert() = runTest {
        val order = mutableListOf<String>()
        executeImeReplaceSteps(
            backspaceCount = 2,
            insertText = "he",
            sendBackspaces = { count ->
                delay(20L)
                order.add("BS:$count")
            },
            sendInsert = { text ->
                order.add("TXT:$text")
            },
        )
        assertEquals(listOf("BS:2", "TXT:he"), order)
    }

    @Test
    fun imeReplaceStepsSkipsZeroBackspacesOrEmptyInsert() = runTest {
        val order = mutableListOf<String>()
        executeImeReplaceSteps(
            backspaceCount = 0,
            insertText = "hi",
            sendBackspaces = { order.add("BS:$it") },
            sendInsert = { order.add("TXT:$it") },
        )
        executeImeReplaceSteps(
            backspaceCount = 1,
            insertText = "",
            sendBackspaces = { order.add("BS:$it") },
            sendInsert = { order.add("TXT:$it") },
        )
        assertEquals(listOf("TXT:hi", "BS:1"), order)
    }
}

@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package dev.flippad.domain

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChordSchedulerTest {

    @Test
    fun sendsModifierFirstThenKeyThenReleasesWithSpacing() = runTest {
        val events = mutableListOf<Triple<Long, Int, List<Int>>>()
        ChordScheduler.sendChord(
            modifiers = KeyModifiers.LCTRL,
            usages = listOf(0x06), // C
            intervalMs = 15L,
        ) { mod, keys ->
            events.add(Triple(currentTime, mod, keys))
        }

        assertEquals(
            listOf(
                Triple(0L, KeyModifiers.LCTRL, emptyList()),
                Triple(15L, KeyModifiers.LCTRL, listOf(0x06)),
                Triple(30L, KeyModifiers.LCTRL, emptyList()),
                Triple(45L, 0, emptyList()),
            ),
            events,
        )
    }

    @Test
    fun clampsIntervalBoundsAndCapsSixKeys() = runTest {
        assertEquals(0L, ChordScheduler.clampInterval(-25L))
        assertEquals(100L, ChordScheduler.clampInterval(500L))
        assertEquals(12L, ChordScheduler.clampInterval(12L))

        val reports = mutableListOf<Pair<Int, List<Int>>>()
        ChordScheduler.sendChord(
            modifiers = 0,
            usages = listOf(0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0A, 0x04, 0x00),
            intervalMs = 0L,
        ) { mod, keys ->
            reports.add(mod to keys)
        }

        assertEquals(listOf(0x04, 0x05, 0x06, 0x07, 0x08, 0x09), reports[reports.size - 2].second)
        assertEquals(0 to emptyList<Int>(), reports.last())
    }

    @Test
    fun emptyChordSendsReleaseOnly() = runTest {
        val reports = mutableListOf<Pair<Int, List<Int>>>()
        ChordScheduler.sendChord(0, emptyList(), intervalMs = 20L) { mod, keys ->
            reports.add(mod to keys)
        }
        assertEquals(listOf(0 to emptyList<Int>()), reports)
    }

    @Test
    fun cancellationStillReleasesHeldKeys() = runTest {
        val reports = mutableListOf<Pair<Int, List<Int>>>()
        val job = launch {
            ChordScheduler.sendChord(
                modifiers = KeyModifiers.LGUI,
                usages = listOf(0x07),
                intervalMs = 50L,
            ) { mod, keys ->
                reports.add(mod to keys)
            }
        }
        delay(20L)
        job.cancelAndJoin()
        assertTrue(reports.isNotEmpty())
        assertEquals(0 to emptyList<Int>(), reports.last())
        assertTrue(job.isCancelled)
    }

    @Test
    fun highIntervalClampsToMaxHundredMs() = runTest {
        val timestamps = mutableListOf<Long>()
        ChordScheduler.sendChord(
            modifiers = KeyModifiers.LALT,
            usages = listOf(HidCharMap.KEY_TAB),
            intervalMs = 999L,
        ) { _, _ ->
            timestamps.add(currentTime)
        }
        // 0ms mod down, 100ms key down, 200ms key up, 300ms all up
        assertEquals(listOf(0L, 100L, 200L, 300L), timestamps)
    }
}

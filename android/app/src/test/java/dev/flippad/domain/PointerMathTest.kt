package dev.flippad.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PointerMathTest {

    @Test
    fun chunksZeroReturnsEmpty() {
        assertTrue(PointerMath.chunks(0).isEmpty())
        assertTrue(PointerMath.scrollChunks(0).isEmpty())
        assertTrue(PointerMath.panChunks(0).isEmpty())
    }

    @Test
    fun chunksWithinLimitReturnsSingleElement() {
        assertEquals(listOf(42), PointerMath.chunks(42))
        assertEquals(listOf(127), PointerMath.chunks(127))
        assertEquals(listOf(-127), PointerMath.chunks(-127))
    }

    @Test
    fun chunksLargePositiveAndNegativePreserveTotal() {
        val pos = PointerMath.chunks(400)
        assertEquals(listOf(127, 127, 127, 19), pos)
        assertEquals(400, pos.sum())
        assertTrue(pos.all { it in -127..127 })

        val neg = PointerMath.chunks(-300)
        assertEquals(listOf(-127, -127, -46), neg)
        assertEquals(-300, neg.sum())
        assertTrue(neg.all { it in -127..127 })
    }

    @Test
    fun chunksSupportsCustomLimitAndRejectsNonPositive() {
        assertEquals(listOf(10, 10, 5), PointerMath.chunks(25, limit = 10))
        assertEquals(listOf(-8, -8, -4), PointerMath.scrollChunks(-20, limit = 8))
        assertEquals(listOf(6, 6, 3), PointerMath.panChunks(15, limit = 6))

        var threw = false
        try {
            PointerMath.chunks(10, limit = 0)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun chunkMouseStateEmitsButtonOnlyPacketAndSplitsAxes() {
        val clickOnly = PointerMath.chunkMouseState(MouseState(buttons = MouseButtons.LEFT or 0xE0))
        assertEquals(1, clickOnly.size)
        assertEquals(MouseState(buttons = MouseButtons.LEFT), clickOnly.single())

        val largeMove = PointerMath.chunkMouseState(
            MouseState(dx = 260, dy = -130, wheel = 10, pan = -300, buttons = MouseButtons.RIGHT)
        )
        assertEquals(3, largeMove.size)
        assertEquals(260, largeMove.sumOf { it.dx })
        assertEquals(-130, largeMove.sumOf { it.dy })
        assertEquals(10, largeMove.sumOf { it.wheel })
        assertEquals(-300, largeMove.sumOf { it.pan })
        assertTrue(largeMove.all { it.buttons == MouseButtons.RIGHT })
        assertTrue(largeMove.all { it.dx in -127..127 && it.dy in -127..127 && it.wheel in -127..127 && it.pan in -127..127 })
    }

    @Test
    fun fractionalAccumulatorCarriesSubPixelRemainderAndResets() {
        val acc = PointerMath.FractionalAccumulator()
        assertEquals(0, acc.apply(0.4f, 1.0f))
        assertEquals(0, acc.apply(0.4f, 1.0f))
        assertEquals(1, acc.apply(0.4f, 1.0f))
        assertEquals(0.2f, acc.pendingFraction, 0.0001f)

        // Negative movement accumulates cleanly
        acc.reset()
        assertEquals(0f, acc.pendingFraction, 0.0f)
        assertEquals(0, acc.apply(-0.3f, 2.0f))
        assertEquals(-1, acc.apply(-0.3f, 2.0f))
        assertEquals(-0.2f, acc.pendingFraction, 0.0001f)

        // Sensitivity & non-finite guard
        acc.reset()
        assertEquals(0, acc.apply(Float.NaN, 1.0f))
        assertEquals(0, acc.apply(1.0f, Float.POSITIVE_INFINITY))
        assertEquals(2, acc.apply(1.25f, 2.0f))
        assertEquals(0.5f, acc.pendingFraction, 0.0001f)
    }
}

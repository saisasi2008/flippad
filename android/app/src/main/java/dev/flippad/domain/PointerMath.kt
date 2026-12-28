package dev.flippad.domain

import kotlin.math.abs
import kotlin.math.max

object PointerMath {
    const val MAX_AXIS_DELTA: Int = 127
    const val MIN_AXIS_DELTA: Int = -127
    private const val MAX_CHUNKS: Int = 4096

    /**
     * Splits a signed integer delta into sequential chunks each within `-limit..limit`
     * whose sum equals [delta]. Returns an empty list for zero delta.
     */
    fun chunks(delta: Int, limit: Int = MAX_AXIS_DELTA): List<Int> {
        require(limit > 0) { "limit must be positive, was $limit" }
        if (delta == 0) return emptyList()

        val maxStep = limit.toLong()
        val absDelta = abs(delta.toLong())
        val estCount = ((absDelta + maxStep - 1L) / maxStep).coerceAtMost(MAX_CHUNKS.toLong()).toInt()
        val result = ArrayList<Int>(estCount)
        var remaining = delta.toLong()
        while (remaining != 0L && result.size < MAX_CHUNKS) {
            val step = when {
                remaining > maxStep -> maxStep
                remaining < -maxStep -> -maxStep
                else -> remaining
            }
            result.add(step.toInt())
            remaining -= step
        }
        return result
    }

    /** Chunks vertical scroll wheel delta into HID-safe signed segments. */
    fun scrollChunks(delta: Int, limit: Int = MAX_AXIS_DELTA): List<Int> = chunks(delta, limit)

    /** Chunks horizontal AC Pan delta into HID-safe signed segments. */
    fun panChunks(delta: Int, limit: Int = MAX_AXIS_DELTA): List<Int> = chunks(delta, limit)

    /**
     * Splits a [MouseState] into one or more packets with all relative axes within `-limit..limit`.
     * Preserves [MouseState.buttons] on every emitted packet and always emits at least one packet
     * so pure button transitions are never dropped.
     */
    fun chunkMouseState(state: MouseState, limit: Int = MAX_AXIS_DELTA): List<MouseState> {
        val dxChunks = chunks(state.dx, limit)
        val dyChunks = chunks(state.dy, limit)
        val wheelChunks = scrollChunks(state.wheel, limit)
        val panChunks = panChunks(state.pan, limit)
        val count = max(max(dxChunks.size, dyChunks.size), max(wheelChunks.size, panChunks.size))
        val maskedButtons = state.buttons and MouseButtons.ALL_MASK
        if (count == 0) {
            return listOf(MouseState(buttons = maskedButtons))
        }
        return List(count) { i ->
            MouseState(
                dx = dxChunks.getOrElse(i) { 0 },
                dy = dyChunks.getOrElse(i) { 0 },
                wheel = wheelChunks.getOrElse(i) { 0 },
                pan = panChunks.getOrElse(i) { 0 },
                buttons = maskedButtons,
            )
        }
    }

    /**
     * Retains sub-pixel fractional movement across frames so slow trackpad/gyro motion
     * remains smooth instead of rounding away to zero.
     */
    class FractionalAccumulator {
        private var remainder: Float = 0f

        val pendingFraction: Float
            get() = remainder

        fun apply(raw: Float, sensitivity: Float = 1f): Int {
            if (!raw.isFinite() || !sensitivity.isFinite()) return 0
            val scaled = raw * sensitivity
            val total = remainder + scaled
            if (!total.isFinite() || abs(total) > 1_000_000_000f) {
                remainder = 0f
                return 0
            }
            val whole = total.toInt()
            remainder = total - whole
            return whole
        }

        fun reset() {
            remainder = 0f
        }
    }
}

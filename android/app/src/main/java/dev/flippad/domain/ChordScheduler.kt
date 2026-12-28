package dev.flippad.domain

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Emits modifier and key HID reports with configurable spacing so host OS stacks
 * reliably latch chords such as Ctrl+C, Win+D, and Ctrl+Shift+Esc.
 */
object ChordScheduler {
    const val DEFAULT_INTERVAL_MS: Long = 12L
    const val MIN_INTERVAL_MS: Long = 0L
    const val MAX_INTERVAL_MS: Long = 100L
    const val MAX_KRO_KEYS: Int = 6

    fun clampInterval(intervalMs: Long): Long = intervalMs.coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS)

    suspend fun sendChord(
        modifiers: Int,
        usages: List<Int>,
        intervalMs: Long = DEFAULT_INTERVAL_MS,
        sendReport: suspend (Int, List<Int>) -> Unit,
    ) {
        val maskedModifiers = modifiers and KeyModifiers.ALL_MASK
        val distinctUsages = usages
            .filter { it in 1..0xE7 }
            .distinct()
            .take(MAX_KRO_KEYS)

        if (maskedModifiers == 0 && distinctUsages.isEmpty()) {
            sendReport(0, emptyList())
            return
        }

        val stepDelay = clampInterval(intervalMs)
        try {
            if (maskedModifiers != 0) {
                sendReport(maskedModifiers, emptyList())
                if (stepDelay > 0L && distinctUsages.isNotEmpty()) {
                    delay(stepDelay)
                }
            }

            if (distinctUsages.isNotEmpty()) {
                val pressed = ArrayList<Int>(distinctUsages.size)
                for (index in distinctUsages.indices) {
                    pressed.add(distinctUsages[index])
                    sendReport(maskedModifiers, pressed.toList())
                    if (stepDelay > 0L && index < distinctUsages.lastIndex) {
                        delay(stepDelay)
                    }
                }
            }

            if (stepDelay > 0L) {
                delay(stepDelay)
            }

            if (maskedModifiers != 0 && distinctUsages.isNotEmpty()) {
                sendReport(maskedModifiers, emptyList())
                if (stepDelay > 0L) {
                    delay(stepDelay)
                }
            }
        } catch (primary: Throwable) {
            try {
                withContext(NonCancellable) {
                    sendReport(0, emptyList())
                }
            } catch (cleanup: Throwable) {
                primary.addSuppressed(cleanup)
            }
            throw primary
        }
        withContext(NonCancellable) {
            sendReport(0, emptyList())
        }
    }
}

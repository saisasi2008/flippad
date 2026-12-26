package dev.flippad.domain

import kotlinx.coroutines.flow.StateFlow

data class TransportStatus(
    val mode: TransportMode,
    val state: LinkState,
    val label: String,
    val rttMs: Int? = null,
    val detail: String? = null,
    val incompatibilityHint: String? = null,
)

data class BondedHost(
    val name: String,
    val address: String,
)

interface FlipPadTransport {
    val mode: TransportMode
    val status: StateFlow<TransportStatus>

    fun connect(target: String? = null)
    fun disconnect()
    fun sendMouse(state: MouseState)
    fun sendKeyboard(payload: KeyEventPayload)
    fun sendConsumer(control: ConsumerControl?)
    fun sendGamepad(state: GamepadState)
    fun sendBattery(percent: Int)
    suspend fun sendText(text: String)
    suspend fun sendMacro(
        steps: List<MacroStep>,
        chordIntervalMs: Long = ChordScheduler.DEFAULT_INTERVAL_MS,
    )
}

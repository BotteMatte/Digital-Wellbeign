package com.example.digitalwellbeign.data.telemetry

/**
 * Pure-Kotlin state machine for single-stage Phase 2 "Continua" friction:
 * - Standard mode: `Idle -> Holding(progress) -> Completed` gated by monotonic `nowMs` (`HOLD_DURATION_MS = 2500L`).
 * - Assistive mode (TalkBack / Switch / Voice / keyboard): `Idle -> Countdown(remainingMs) -> ReadyTap -> Completed`.
 */
class HoldToContinueController(
    private val holdDurationMs: Long = HOLD_DURATION_MS
) {

    companion object {
        const val HOLD_DURATION_MS = 2_500L
    }

    sealed interface HoldUiState {
        data object Idle : HoldUiState
        data class Holding(val progress: Float) : HoldUiState
        data class Countdown(val remainingMs: Long) : HoldUiState
        data object ReadyTap : HoldUiState
        data object Completed : HoldUiState
    }

    private var state: HoldUiState = HoldUiState.Idle
    private var startTimeMs: Long = -1L

    val currentState: HoldUiState
        get() = state

    fun onPressDown(nowMs: Long): HoldUiState {
        if (state is HoldUiState.Completed) return state
        startTimeMs = nowMs
        state = HoldUiState.Holding(0f)
        return state
    }

    fun onTick(nowMs: Long): HoldUiState {
        return when (state) {
            is HoldUiState.Holding -> {
                val elapsed = (nowMs - startTimeMs).coerceAtLeast(0L)
                if (elapsed >= holdDurationMs) {
                    state = HoldUiState.Completed
                } else {
                    val progress = (elapsed.toFloat() / holdDurationMs.toFloat()).coerceIn(0f, 1f)
                    state = HoldUiState.Holding(progress)
                }
                state
            }

            is HoldUiState.Countdown -> {
                val elapsed = (nowMs - startTimeMs).coerceAtLeast(0L)
                val remaining = (holdDurationMs - elapsed).coerceAtLeast(0L)
                state = if (remaining == 0L) {
                    HoldUiState.ReadyTap
                } else {
                    HoldUiState.Countdown(remaining)
                }
                state
            }

            else -> state
        }
    }

    fun onPressReleaseOrCancel(): HoldUiState {
        if (state is HoldUiState.Holding) {
            startTimeMs = -1L
            state = HoldUiState.Idle
        }
        return state
    }

    fun onAssistiveStart(nowMs: Long): HoldUiState {
        if (state is HoldUiState.Completed || state is HoldUiState.ReadyTap) return state
        if (state is HoldUiState.Countdown) return onTick(nowMs)
        startTimeMs = nowMs
        state = HoldUiState.Countdown(holdDurationMs)
        return state
    }

    fun onAssistiveTap(nowMs: Long): HoldUiState {
        if (state is HoldUiState.Completed) return state
        if (state is HoldUiState.Idle) {
            return onAssistiveStart(nowMs)
        }
        if (state is HoldUiState.Countdown) {
            onTick(nowMs)
        }
        if (state is HoldUiState.ReadyTap) {
            state = HoldUiState.Completed
        }
        return state
    }

    fun reset(): HoldUiState {
        startTimeMs = -1L
        state = HoldUiState.Idle
        return state
    }
}

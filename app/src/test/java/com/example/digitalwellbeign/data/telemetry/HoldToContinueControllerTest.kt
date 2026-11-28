package com.example.digitalwellbeign.data.telemetry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HoldToContinueControllerTest {

    @Test
    fun completesOnlyAfterFullMonotonic2500MsHold() {
        val controller = HoldToContinueController(holdDurationMs = 2_500L)
        assertEquals(HoldToContinueController.HoldUiState.Idle, controller.currentState)

        val down = controller.onPressDown(1_000L)
        assertEquals(HoldToContinueController.HoldUiState.Holding(0f), down)

        val mid = controller.onTick(2_250L)
        assertTrue(mid is HoldToContinueController.HoldUiState.Holding)
        assertEquals(0.5f, (mid as HoldToContinueController.HoldUiState.Holding).progress, 0.001f)

        val done = controller.onTick(3_500L)
        assertEquals(HoldToContinueController.HoldUiState.Completed, done)
    }

    @Test
    fun earlyReleaseOrCancelResetsToIdle() {
        val controller = HoldToContinueController(holdDurationMs = 2_500L)
        controller.onPressDown(100L)
        controller.onTick(1_500L)
        assertEquals(HoldToContinueController.HoldUiState.Idle, controller.onPressReleaseOrCancel())
        assertEquals(HoldToContinueController.HoldUiState.Idle, controller.onTick(5_000L))
    }

    @Test
    fun assistiveModeRequiresCountdownBeforeTapCompletes() {
        val controller = HoldToContinueController(holdDurationMs = 2_500L)

        val started = controller.onAssistiveStart(1_000L)
        assertEquals(HoldToContinueController.HoldUiState.Countdown(2_500L), started)

        // Premature tap before 2500ms does not complete
        val earlyTap = controller.onAssistiveTap(2_000L)
        assertEquals(HoldToContinueController.HoldUiState.Countdown(1_500L), earlyTap)

        // Reaching 2500ms transitions to ReadyTap
        val ready = controller.onTick(3_500L)
        assertEquals(HoldToContinueController.HoldUiState.ReadyTap, ready)

        // Standard tap now completes
        val completed = controller.onAssistiveTap(3_600L)
        assertEquals(HoldToContinueController.HoldUiState.Completed, completed)
    }
}

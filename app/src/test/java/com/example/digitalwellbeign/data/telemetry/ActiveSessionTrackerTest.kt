package com.example.digitalwellbeign.data.telemetry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ActiveSessionTrackerTest {

    @Before
    fun setup() {
        ActiveSessionTracker.endSession()
        ActiveSessionTracker.setServiceRunning(false)
    }

    @Test
    fun testInitialState() {
        assertFalse(ActiveSessionTracker.isServiceRunning.value)
        assertNull(ActiveSessionTracker.activePackage.value)
        assertNull(ActiveSessionTracker.activeSessionId.value)
        assertEquals(0L, ActiveSessionTracker.activeSessionDurationSec.value)
    }

    @Test
    fun testStartSessionUpdatesState() {
        ActiveSessionTracker.setServiceRunning(true)
        assertTrue(ActiveSessionTracker.isServiceRunning.value)

        ActiveSessionTracker.startSession(101L, "com.instagram.android")
        assertEquals(101L, ActiveSessionTracker.activeSessionId.value)
        assertEquals("com.instagram.android", ActiveSessionTracker.activePackage.value)
        assertEquals(0L, ActiveSessionTracker.activeSessionDurationSec.value)

        ActiveSessionTracker.updateDuration(12L)
        assertEquals(12L, ActiveSessionTracker.activeSessionDurationSec.value)

        ActiveSessionTracker.endSession()
        assertNull(ActiveSessionTracker.activeSessionId.value)
        assertNull(ActiveSessionTracker.activePackage.value)
        assertEquals(0L, ActiveSessionTracker.activeSessionDurationSec.value)
    }
}

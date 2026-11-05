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
        ActiveSessionTracker.clearSnippets()
        ActiveSessionTracker.setServiceRunning(false)
    }

    @Test
    fun testInitialState() {
        assertFalse(ActiveSessionTracker.isServiceRunning.value)
        assertNull(ActiveSessionTracker.activePackage.value)
        assertNull(ActiveSessionTracker.activeSessionId.value)
        assertEquals(0L, ActiveSessionTracker.activeSessionDurationSec.value)
        assertEquals(0, ActiveSessionTracker.scrollCountInSession.value)
        assertEquals(0, ActiveSessionTracker.activeClickCountInSession.value)
        assertEquals(0L, ActiveSessionTracker.averageDwellTimeMs.value)
        assertFalse(ActiveSessionTracker.isPassiveScrolling.value)
        assertTrue(ActiveSessionTracker.lastCapturedSnippets.value.isEmpty())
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
        assertEquals(0, ActiveSessionTracker.scrollCountInSession.value)
        assertFalse(ActiveSessionTracker.isPassiveScrolling.value)
    }

    @Test
    fun testScrollCountAndPassiveDoomscrollingDetection() {
        val baseTime = System.currentTimeMillis()

        // 7 scroll consecutivi veloci (dwell 1500ms): non ancora passivo (< 8 scroll)
        for (i in 1..7) {
            ActiveSessionTracker.recordScroll(baseTime + i * 1500L, 1500L)
            assertFalse(ActiveSessionTracker.isPassiveScrolling.value)
        }
        assertEquals(7, ActiveSessionTracker.scrollCountInSession.value)
        assertEquals(1500L, ActiveSessionTracker.averageDwellTimeMs.value)

        // 8° scroll: raggiunge la soglia minima di doomscrolling passivo (8 scroll in 60s, 0 click, dwell basso)
        ActiveSessionTracker.recordScroll(baseTime + 8 * 1500L, 1500L)
        assertEquals(8, ActiveSessionTracker.scrollCountInSession.value)
        assertTrue(ActiveSessionTracker.isPassiveScrolling.value)

        // 1 interazione attiva (es. 1 click consentito): rimane passivo
        ActiveSessionTracker.recordActiveInteraction(baseTime + 9 * 1500L)
        assertEquals(1, ActiveSessionTracker.activeClickCountInSession.value)
        assertTrue(ActiveSessionTracker.isPassiveScrolling.value)

        // 2a interazione attiva (es. digitazione o click): l'utente è attivo, isPassiveScrolling diventa false
        ActiveSessionTracker.recordActiveInteraction(baseTime + 10 * 1500L)
        assertEquals(2, ActiveSessionTracker.activeClickCountInSession.value)
        assertFalse(ActiveSessionTracker.isPassiveScrolling.value)
    }

    @Test
    fun testCapturedSnippetsMaxCapacityAndDeduplication() {
        val batch1 = listOf("Mountain Bike Dolomites", "#gravelbike", "Colnago V4Rs")
        ActiveSessionTracker.addCapturedSnippets(batch1)
        assertEquals(3, ActiveSessionTracker.lastCapturedSnippets.value.size)

        // Aggiunta duplicati e nuovi snippet
        val batch2 = listOf("Colnago V4Rs", "Pinarello Dogma", "Strava KOM", "Selle Italia", "Campagnolo Ekar")
        ActiveSessionTracker.addCapturedSnippets(batch2)
        // 3 originali + 4 unici nuovi = 7
        assertEquals(7, ActiveSessionTracker.lastCapturedSnippets.value.size)

        // Aggiungiamo altri elementi per superare il limite massimo di 10
        val batch3 = listOf("Topic1", "Topic2", "Topic3", "Topic4", "Topic5", "Topic6")
        ActiveSessionTracker.addCapturedSnippets(batch3)
        assertEquals(10, ActiveSessionTracker.lastCapturedSnippets.value.size)
        // I più recenti devono comparire in cima
        assertTrue(ActiveSessionTracker.lastCapturedSnippets.value.contains("Topic1"))
    }
}

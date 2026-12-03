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
        ActiveSessionTracker.resetMetrics()
        ActiveSessionTracker.clearSnippets()
        ActiveSessionTracker.setServiceRunning(false)
        ActiveSessionTracker.setThresholds(
            ActiveSessionTracker.DEFAULT_PRE_ALERT_THRESHOLD,
            ActiveSessionTracker.DEFAULT_INTERVENTION_THRESHOLD
        )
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
        assertFalse(ActiveSessionTracker.hasEverBeenPassiveInSession.value)
        assertEquals(0.0, ActiveSessionTracker.weightedScrollScore.value, 1e-6)
        assertEquals(12, ActiveSessionTracker.preAlertThreshold.value)
        assertEquals(20, ActiveSessionTracker.interventionThreshold.value)
        assertEquals(InterventionPhase.NONE, ActiveSessionTracker.interventionPhase.value)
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
    fun testEndSessionPreservesLastMetricsAndResetsPhase() {
        ActiveSessionTracker.setThresholds(1, 4)
        ActiveSessionTracker.startSession(102L, "com.instagram.android")
        val now = System.currentTimeMillis()
        ActiveSessionTracker.recordScroll(now, 1200L)
        ActiveSessionTracker.recordScroll(now + 1000L, 1400L)
        ActiveSessionTracker.recordScroll(now + 2000L, 1200L)
        ActiveSessionTracker.recordScroll(now + 3000L, 1400L)
        ActiveSessionTracker.recordActiveInteraction(now + 4000L)

        assertEquals(4, ActiveSessionTracker.scrollCountInSession.value)
        assertEquals(1, ActiveSessionTracker.activeClickCountInSession.value)
        assertEquals(1300L, ActiveSessionTracker.averageDwellTimeMs.value)
        assertEquals(4.0, ActiveSessionTracker.weightedScrollScore.value, 1e-6)
        assertEquals(InterventionPhase.INTERVENTION, ActiveSessionTracker.interventionPhase.value)

        // Quando la sessione termina, le metriche e lo score rimangono per la Dashboard ma phase torna NONE
        ActiveSessionTracker.endSession()
        assertNull(ActiveSessionTracker.activeSessionId.value)
        assertNull(ActiveSessionTracker.activePackage.value)
        assertEquals(4, ActiveSessionTracker.scrollCountInSession.value)
        assertEquals(1, ActiveSessionTracker.activeClickCountInSession.value)
        assertEquals(1300L, ActiveSessionTracker.averageDwellTimeMs.value)
        assertEquals(4.0, ActiveSessionTracker.weightedScrollScore.value, 1e-6)
        assertEquals(InterventionPhase.NONE, ActiveSessionTracker.interventionPhase.value)

        // All'avvio di una nuova sessione social, i contatori e lo score vengono resettati
        ActiveSessionTracker.startSession(103L, "com.instagram.android")
        assertEquals(0, ActiveSessionTracker.scrollCountInSession.value)
        assertEquals(0, ActiveSessionTracker.activeClickCountInSession.value)
        assertEquals(0L, ActiveSessionTracker.averageDwellTimeMs.value)
        assertEquals(0.0, ActiveSessionTracker.weightedScrollScore.value, 1e-6)
        assertEquals(InterventionPhase.NONE, ActiveSessionTracker.interventionPhase.value)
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

        // 8° scroll: raggiunge la soglia minima di doomscrolling passivo
        ActiveSessionTracker.recordScroll(baseTime + 8 * 1500L, 1500L)
        assertEquals(8, ActiveSessionTracker.scrollCountInSession.value)
        assertTrue(ActiveSessionTracker.isPassiveScrolling.value)

        // 1 interazione attiva: rimane passivo
        ActiveSessionTracker.recordActiveInteraction(baseTime + 9 * 1500L)
        assertEquals(1, ActiveSessionTracker.activeClickCountInSession.value)
        assertTrue(ActiveSessionTracker.isPassiveScrolling.value)

        // 2a interazione attiva: isPassiveScrolling diventa false, hasEverBeenPassiveInSession resta true
        ActiveSessionTracker.recordActiveInteraction(baseTime + 10 * 1500L)
        assertEquals(2, ActiveSessionTracker.activeClickCountInSession.value)
        assertFalse(ActiveSessionTracker.isPassiveScrolling.value)
        assertTrue(ActiveSessionTracker.hasEverBeenPassiveInSession.value)
    }

    @Test
    fun testComputeScrollWeightLinearDecay() {
        assertEquals(1.0, ActiveSessionTracker.computeScrollWeight(0L), 1e-6)
        assertEquals(1.0, ActiveSessionTracker.computeScrollWeight(4_500L), 1e-6)
        assertEquals(0.5, ActiveSessionTracker.computeScrollWeight(9_750L), 1e-6)
        assertEquals(0.0, ActiveSessionTracker.computeScrollWeight(15_000L), 1e-6)
        assertEquals(0.0, ActiveSessionTracker.computeScrollWeight(25_000L), 1e-6)
    }

    @Test
    fun testTwoPhaseTransitionsAndCycleReset() {
        ActiveSessionTracker.startSession(200L, "com.instagram.android")
        ActiveSessionTracker.setThresholds(3, 6)
        assertEquals(3, ActiveSessionTracker.preAlertThreshold.value)
        assertEquals(6, ActiveSessionTracker.interventionThreshold.value)
        assertEquals(InterventionPhase.NONE, ActiveSessionTracker.interventionPhase.value)

        val now = System.currentTimeMillis()
        // 2 scroll veloci -> NONE
        ActiveSessionTracker.recordScroll(now + 1000L, 1000L)
        ActiveSessionTracker.recordScroll(now + 2000L, 1000L)
        assertEquals(InterventionPhase.NONE, ActiveSessionTracker.interventionPhase.value)

        // 3° scroll -> PRE_ALERT
        ActiveSessionTracker.recordScroll(now + 3000L, 1000L)
        assertEquals(3.0, ActiveSessionTracker.weightedScrollScore.value, 1e-6)
        assertEquals(InterventionPhase.PRE_ALERT, ActiveSessionTracker.interventionPhase.value)

        // 4°, 5° e 6° scroll -> INTERVENTION
        ActiveSessionTracker.recordScroll(now + 4000L, 1000L)
        assertEquals(InterventionPhase.PRE_ALERT, ActiveSessionTracker.interventionPhase.value)
        ActiveSessionTracker.recordScroll(now + 5000L, 1000L)
        assertEquals(InterventionPhase.PRE_ALERT, ActiveSessionTracker.interventionPhase.value)
        ActiveSessionTracker.recordScroll(now + 6000L, 1000L)
        assertEquals(6.0, ActiveSessionTracker.weightedScrollScore.value, 1e-6)
        assertEquals(InterventionPhase.INTERVENTION, ActiveSessionTracker.interventionPhase.value)

        // Trailing fling durante INTERVENTION: aggiorna contatore grezzo ma non muta score pesato
        ActiveSessionTracker.recordScroll(now + 7000L, 1000L)
        assertEquals(7, ActiveSessionTracker.scrollCountInSession.value)
        assertEquals(6.0, ActiveSessionTracker.weightedScrollScore.value, 1e-6)
        assertEquals(InterventionPhase.INTERVENTION, ActiveSessionTracker.interventionPhase.value)

        // Reset ciclo preserva i contatori grezzi
        ActiveSessionTracker.resetInterventionCycle()
        assertEquals(0.0, ActiveSessionTracker.weightedScrollScore.value, 1e-6)
        assertEquals(InterventionPhase.NONE, ActiveSessionTracker.interventionPhase.value)
        assertEquals(7, ActiveSessionTracker.scrollCountInSession.value)
        assertEquals(1000L, ActiveSessionTracker.averageDwellTimeMs.value)
    }

    @Test
    fun testSlowBrowsingDelaysPreAlert() {
        ActiveSessionTracker.startSession(210L, "com.instagram.android")
        ActiveSessionTracker.setThresholds(3, 6)
        val now = System.currentTimeMillis()

        // 4 scroll lenti da 9750ms (peso 0.5 ciascuno) -> score 2.0 < 3.0 (NONE)
        for (i in 1..4) {
            ActiveSessionTracker.recordScroll(now + i * 9750L, 9_750L)
        }
        assertEquals(4, ActiveSessionTracker.scrollCountInSession.value)
        assertEquals(2.0, ActiveSessionTracker.weightedScrollScore.value, 1e-6)
        assertEquals(InterventionPhase.NONE, ActiveSessionTracker.interventionPhase.value)

        // 2 scroll con pausa lunga >= 15s (peso 0.0) -> score resta 2.0 (NONE)
        ActiveSessionTracker.recordScroll(now + 60_000L, 15_000L)
        ActiveSessionTracker.recordScroll(now + 80_000L, 20_000L)
        assertEquals(2.0, ActiveSessionTracker.weightedScrollScore.value, 1e-6)
        assertEquals(InterventionPhase.NONE, ActiveSessionTracker.interventionPhase.value)
    }

    @Test
    fun testWellbeingInterventionDoesNotTriggerForNonInstagramPackages() {
        ActiveSessionTracker.startSession(300L, "com.android.chrome")
        ActiveSessionTracker.setThresholds(2, 5)

        val now = System.currentTimeMillis()
        for (i in 1..5) {
            ActiveSessionTracker.recordScroll(now + i * 1000L, 1000L)
        }
        assertEquals(5, ActiveSessionTracker.scrollCountInSession.value)
        assertEquals(0.0, ActiveSessionTracker.weightedScrollScore.value, 1e-6)
        assertEquals(InterventionPhase.NONE, ActiveSessionTracker.interventionPhase.value)
    }

    @Test
    fun testPrimeInstagramSessionHandoffPreventsStaleBleedAndReset() {
        // Sessione precedente chiusa con score residuo
        ActiveSessionTracker.setServiceRunning(true)
        ActiveSessionTracker.startSession(400L, "com.instagram.android")
        ActiveSessionTracker.recordScroll(1000L, 1000L)
        ActiveSessionTracker.endSession()
        assertEquals(1.0, ActiveSessionTracker.weightedScrollScore.value, 1e-6)

        // Nuova apertura Instagram prima del poll di UsageMonitorService
        ActiveSessionTracker.primeInstagramSessionIfNeeded()
        assertEquals("com.instagram.android", ActiveSessionTracker.activePackage.value)
        assertNull(ActiveSessionTracker.activeSessionId.value)
        assertEquals(0.0, ActiveSessionTracker.weightedScrollScore.value, 1e-6)

        // Scroll nei primi 0–3s
        ActiveSessionTracker.recordScroll(2000L, 1000L, "com.instagram.android")
        assertEquals(1.0, ActiveSessionTracker.weightedScrollScore.value, 1e-6)

        // UsageMonitorService aggancia l'ID senza azzerare lo scroll iniziale
        ActiveSessionTracker.startSession(401L, "com.instagram.android")
        assertEquals(401L, ActiveSessionTracker.activeSessionId.value)
        assertEquals(1.0, ActiveSessionTracker.weightedScrollScore.value, 1e-6)
    }

    @Test
    fun testSetThresholdsClampingAndActiveOnlyReevaluation() {
        ActiveSessionTracker.setThresholds(0, 100)
        assertEquals(1, ActiveSessionTracker.preAlertThreshold.value)
        assertEquals(50, ActiveSessionTracker.interventionThreshold.value)

        // Con sessione chiusa (activePackage == null), abbassare le soglie non attiva PRE_ALERT/INTERVENTION
        ActiveSessionTracker.startSession(500L, "com.instagram.android")
        for (i in 1..5) {
            ActiveSessionTracker.recordScroll(i * 1000L, 1000L)
        }
        ActiveSessionTracker.endSession()

        ActiveSessionTracker.setThresholds(2, 5)
        assertEquals(InterventionPhase.NONE, ActiveSessionTracker.interventionPhase.value)

        // Con sessione Instagram attiva, rivaluta subito la fase
        ActiveSessionTracker.startSession(501L, "com.instagram.android")
        for (i in 1..5) {
            ActiveSessionTracker.recordScroll(6000L + i * 1000L, 1000L)
        }
        assertEquals(InterventionPhase.INTERVENTION, ActiveSessionTracker.interventionPhase.value)

        ActiveSessionTracker.setThresholds(10, 20)
        assertEquals(InterventionPhase.NONE, ActiveSessionTracker.interventionPhase.value)
    }

    @Test
    fun testNormalizeAndDirectionalAdjustmentsEnforceMinGap3() {
        assertEquals(10 to 13, ActiveSessionTracker.normalizeThresholds(10, 11))
        assertEquals(47 to 50, ActiveSessionTracker.normalizeThresholds(49, 50))
        assertEquals(47 to 50, ActiveSessionTracker.normalizeThresholds(50, 50))
        assertEquals(1 to 4, ActiveSessionTracker.normalizeThresholds(0, 1))

        // Spinta verso l'alto di intervention quando si alza preAlert
        assertEquals(14 to 17, ActiveSessionTracker.adjustPreAlertThreshold(10, 15, 14))
        assertEquals(47 to 50, ActiveSessionTracker.adjustPreAlertThreshold(40, 48, 50))

        // Spinta verso il basso di preAlert quando si abbassa intervention
        assertEquals(11 to 14, ActiveSessionTracker.adjustInterventionThreshold(12, 20, 14))
        assertEquals(1 to 4, ActiveSessionTracker.adjustInterventionThreshold(10, 20, 2))
    }

    @Test
    fun testCapturedSnippetsMaxCapacityAndDeduplication() {
        val batch1 = listOf("Mountain Bike Dolomites", "#gravelbike", "Colnago V4Rs")
        ActiveSessionTracker.addCapturedSnippets(batch1)
        assertEquals(3, ActiveSessionTracker.lastCapturedSnippets.value.size)

        val batch2 = listOf("Colnago V4Rs", "Pinarello Dogma", "Strava KOM", "Selle Italia", "Campagnolo Ekar")
        ActiveSessionTracker.addCapturedSnippets(batch2)
        assertEquals(7, ActiveSessionTracker.lastCapturedSnippets.value.size)

        val batch3 = listOf("Topic1", "Topic2", "Topic3", "Topic4", "Topic5", "Topic6")
        ActiveSessionTracker.addCapturedSnippets(batch3)
        assertEquals(10, ActiveSessionTracker.lastCapturedSnippets.value.size)
        assertTrue(ActiveSessionTracker.lastCapturedSnippets.value.contains("Topic1"))
    }

    @Test
    fun testMonitoringPauseToggleAndResetOnServiceStop() {
        assertFalse(ActiveSessionTracker.isMonitoringPaused.value)

        ActiveSessionTracker.setServiceRunning(true)
        assertTrue(ActiveSessionTracker.toggleMonitoringPaused())
        assertTrue(ActiveSessionTracker.isMonitoringPaused.value)

        assertFalse(ActiveSessionTracker.toggleMonitoringPaused())
        assertFalse(ActiveSessionTracker.isMonitoringPaused.value)

        ActiveSessionTracker.setMonitoringPaused(true)
        assertTrue(ActiveSessionTracker.isMonitoringPaused.value)

        // Fermare il servizio azzera anche lo stato di pausa
        ActiveSessionTracker.setServiceRunning(false)
        assertFalse(ActiveSessionTracker.isMonitoringPaused.value)
    }
}

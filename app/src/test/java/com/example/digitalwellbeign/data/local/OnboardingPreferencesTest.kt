package com.example.digitalwellbeign.data.local

import android.content.SharedPreferences
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingPreferencesTest {

    private val preferencesMap = mutableMapOf<String, Any?>()
    private val listeners = mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>()

    private val fakeEditor = object : SharedPreferences.Editor {
        private val tempMap = mutableMapOf<String, Any?>()
        private var cleared = false

        override fun putString(key: String, value: String?): SharedPreferences.Editor {
            tempMap[key] = value
            return this
        }

        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = this

        override fun putInt(key: String, value: Int): SharedPreferences.Editor {
            tempMap[key] = value
            return this
        }

        override fun putLong(key: String, value: Long): SharedPreferences.Editor {
            tempMap[key] = value
            return this
        }

        override fun putFloat(key: String, value: Float): SharedPreferences.Editor {
            tempMap[key] = value
            return this
        }

        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor {
            tempMap[key] = value
            return this
        }

        override fun remove(key: String): SharedPreferences.Editor {
            tempMap.remove(key)
            preferencesMap.remove(key)
            return this
        }

        override fun clear(): SharedPreferences.Editor {
            tempMap.clear()
            preferencesMap.clear()
            cleared = true
            return this
        }

        override fun commit(): Boolean {
            apply()
            return true
        }

        override fun apply() {
            if (cleared) {
                cleared = false
                listeners.toList().forEach { it.onSharedPreferenceChanged(fakePrefs, null) }
            }
            preferencesMap.putAll(tempMap)
            val changedKeys = tempMap.keys.toList()
            tempMap.clear()
            changedKeys.forEach { key ->
                listeners.toList().forEach { it.onSharedPreferenceChanged(fakePrefs, key) }
            }
        }
    }

    private val fakePrefs: SharedPreferences = object : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = preferencesMap

        override fun getString(key: String, defValue: String?): String? =
            preferencesMap[key] as? String ?: defValue

        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = defValues

        override fun getInt(key: String, defValue: Int): Int =
            preferencesMap[key] as? Int ?: defValue

        override fun getLong(key: String, defValue: Long): Long =
            preferencesMap[key] as? Long ?: defValue

        override fun getFloat(key: String, defValue: Float): Float =
            preferencesMap[key] as? Float ?: defValue

        override fun getBoolean(key: String, defValue: Boolean): Boolean =
            preferencesMap[key] as? Boolean ?: defValue

        override fun contains(key: String): Boolean = preferencesMap.containsKey(key)

        override fun edit(): SharedPreferences.Editor = fakeEditor

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
            listeners.add(listener)
        }

        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
            listeners.remove(listener)
        }
    }

    private lateinit var onboardingPrefs: OnboardingPreferences

    @Before
    fun setup() {
        preferencesMap.clear()
        listeners.clear()
        onboardingPrefs = OnboardingPreferences(fakePrefs)
    }

    @Test
    fun testInitialStatus_isNotRequested() {
        assertEquals(ExportRequestStatus.NOT_REQUESTED, onboardingPrefs.exportRequestStatus)
        assertEquals(0L, onboardingPrefs.requestTimestamp)
        assertNull(onboardingPrefs.downloadTreeUri)
    }

    @Test
    fun testMarkRequestWaiting_setsStatusAndTimestamp() {
        val testTime = 1700000000000L
        onboardingPrefs.markRequestWaiting(testTime)

        assertEquals(ExportRequestStatus.WAITING_EMAIL, onboardingPrefs.exportRequestStatus)
        assertEquals(testTime, onboardingPrefs.requestTimestamp)
    }

    @Test
    fun testMarkCompleted_updatesStatus() {
        onboardingPrefs.markRequestWaiting(1000L)
        assertEquals(ExportRequestStatus.WAITING_EMAIL, onboardingPrefs.exportRequestStatus)

        onboardingPrefs.markCompleted()
        assertEquals(ExportRequestStatus.COMPLETED, onboardingPrefs.exportRequestStatus)
        assertEquals(1000L, onboardingPrefs.requestTimestamp)
    }

    @Test
    fun testResetStatus_restoresNotRequestedAndClearsTimestamp() {
        onboardingPrefs.markRequestWaiting(5000L)
        onboardingPrefs.resetStatus()

        assertEquals(ExportRequestStatus.NOT_REQUESTED, onboardingPrefs.exportRequestStatus)
        assertEquals(0L, onboardingPrefs.requestTimestamp)
    }

    @Test
    fun testDownloadTreeUri_persistence() {
        val testUri = "content://com.android.externalstorage.documents/tree/primary%3ADownload"
        onboardingPrefs.downloadTreeUri = testUri

        assertEquals(testUri, onboardingPrefs.downloadTreeUri)
    }

    @Test
    fun testThresholds_defaultsAre12And20() {
        assertEquals(12, onboardingPrefs.preAlertThreshold)
        assertEquals(20, onboardingPrefs.interventionThreshold)
    }

    @Test
    fun testThresholds_persistenceAndResetStatusPreservation() {
        onboardingPrefs.setThresholds(10, 18)
        assertEquals(10, onboardingPrefs.preAlertThreshold)
        assertEquals(18, onboardingPrefs.interventionThreshold)

        onboardingPrefs.markRequestWaiting(9999L)
        onboardingPrefs.resetStatus()
        assertEquals(10, onboardingPrefs.preAlertThreshold)
        assertEquals(18, onboardingPrefs.interventionThreshold)
    }

    @Test
    fun testThresholds_clampingAndStrictOrdering() {
        onboardingPrefs.setThresholds(-5, 100)
        assertEquals(1, onboardingPrefs.preAlertThreshold)
        assertEquals(50, onboardingPrefs.interventionThreshold)

        // preAlert == intervention -> intervention pushed to preAlert + 3
        onboardingPrefs.setThresholds(20, 20)
        assertEquals(20, onboardingPrefs.preAlertThreshold)
        assertEquals(23, onboardingPrefs.interventionThreshold)

        // preAlert == 49, intervention == 10 -> preAlert = 47, intervention = 50
        onboardingPrefs.setThresholds(49, 10)
        assertEquals(47, onboardingPrefs.preAlertThreshold)
        assertEquals(50, onboardingPrefs.interventionThreshold)

        // Corrupted persisted values normalized on read
        preferencesMap["pre_alert_threshold"] = 50
        preferencesMap["intervention_threshold"] = 50
        assertEquals(47, onboardingPrefs.preAlertThreshold)
        assertEquals(50, onboardingPrefs.interventionThreshold)

        // Legacy persisted pair with gap < 3 normalized on read
        preferencesMap["pre_alert_threshold"] = 12
        preferencesMap["intervention_threshold"] = 13
        assertEquals(12, onboardingPrefs.preAlertThreshold)
        assertEquals(15, onboardingPrefs.interventionThreshold)
    }

    @Test
    fun testLastRejectedAutoScanSignature_persistenceAndClearing() {
        assertNull(onboardingPrefs.lastRejectedAutoScanSignature)

        val sig = "content://downloads/instagram-1.zip|1700000000|120000000"
        onboardingPrefs.lastRejectedAutoScanSignature = sig
        assertEquals(sig, onboardingPrefs.lastRejectedAutoScanSignature)

        onboardingPrefs.markCompleted()
        assertNull(onboardingPrefs.lastRejectedAutoScanSignature)

        onboardingPrefs.lastRejectedAutoScanSignature = sig
        onboardingPrefs.resetStatus()
        assertNull(onboardingPrefs.lastRejectedAutoScanSignature)
    }

    @Test
    fun testExportStatusFlow_emitsTransitionsAndClear() = runTest {
        val emissions = mutableListOf<ExportRequestStatus>()
        val collectJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            onboardingPrefs.exportStatusFlow.take(5).toList(emissions)
        }

        onboardingPrefs.markRequestWaiting(1000L)
        onboardingPrefs.markCompleted()
        onboardingPrefs.resetStatus()
        onboardingPrefs.markRequestWaiting(2000L)
        fakePrefs.edit().clear().apply()

        collectJob.join()
        assertEquals(
            listOf(
                ExportRequestStatus.NOT_REQUESTED,
                ExportRequestStatus.WAITING_EMAIL,
                ExportRequestStatus.COMPLETED,
                ExportRequestStatus.NOT_REQUESTED,
                ExportRequestStatus.WAITING_EMAIL
            ),
            emissions
        )
        assertEquals(ExportRequestStatus.NOT_REQUESTED, onboardingPrefs.exportRequestStatus)
    }

    @Test
    fun testExportStatusFlow_emitsNotRequestedOnNullKeyClear() = runTest {
        onboardingPrefs.markCompleted()
        val emissions = mutableListOf<ExportRequestStatus>()
        val collectJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            onboardingPrefs.exportStatusFlow.take(2).toList(emissions)
        }

        fakePrefs.edit().clear().apply()
        collectJob.join()

        assertEquals(
            listOf(ExportRequestStatus.COMPLETED, ExportRequestStatus.NOT_REQUESTED),
            emissions
        )
    }
}

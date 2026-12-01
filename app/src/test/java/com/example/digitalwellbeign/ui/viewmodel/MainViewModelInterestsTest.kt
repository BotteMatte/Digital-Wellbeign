package com.example.digitalwellbeign.ui.viewmodel

import android.content.SharedPreferences
import com.example.digitalwellbeign.data.local.BatchValidationResult
import com.example.digitalwellbeign.data.local.ExportRequestStatus
import com.example.digitalwellbeign.data.local.InterventionEventEntity
import com.example.digitalwellbeign.data.local.MindWanderingPhraseEntity
import com.example.digitalwellbeign.data.local.OnboardingPreferences
import com.example.digitalwellbeign.data.local.SessionMetricEntity
import com.example.digitalwellbeign.data.local.UserInterestEntity
import com.example.digitalwellbeign.data.local.WellbeingDao
import com.example.digitalwellbeign.data.parser.GdprZipParser
import com.example.digitalwellbeign.data.parser.InterestCompactor
import com.example.digitalwellbeign.data.repository.WellbeingRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelInterestsTest {

    private val testDispatcher = StandardTestDispatcher()

    private class FakeDao : WellbeingDao {
        val interests = MutableStateFlow<List<UserInterestEntity>>(emptyList())
        val phrases = MutableStateFlow<List<MindWanderingPhraseEntity>>(emptyList())

        override suspend fun insertInterests(interests: List<UserInterestEntity>) {
            this.interests.value = this.interests.value + interests
        }

        override fun getAllInterests(): Flow<List<UserInterestEntity>> =
            interests.map { list ->
                list.filter { it.category != InterestCompactor.CATEGORY_SECONDARY_LOCATION }
            }

        override fun getLocationsOfInterest(): Flow<List<UserInterestEntity>> =
            interests.map { list -> list.filter { it.category == InterestCompactor.CATEGORY_LOCATION } }

        override suspend fun getInterestsCount(): Int = interests.value.size

        override suspend fun getTopMacroInterestsOnce(limit: Int): List<UserInterestEntity> =
            interests.value.filter {
                it.category != InterestCompactor.CATEGORY_LOCATION &&
                    it.category != InterestCompactor.CATEGORY_SECONDARY_LOCATION
            }.take(limit)

        override suspend fun getLocationCount(): Int =
            interests.value.count { it.category == InterestCompactor.CATEGORY_LOCATION }

        override suspend fun deleteUnwantedInterests(): Int = 0
        override suspend fun deleteFollowRelatedInterests(): Int = 0

        override suspend fun clearAllInterests() {
            interests.value = emptyList()
        }

        override suspend fun clearMacroInterests() {
            interests.value = interests.value.filter {
                it.category == InterestCompactor.CATEGORY_LOCATION ||
                    it.category == InterestCompactor.CATEGORY_SECONDARY_LOCATION
            }
        }

        override suspend fun insertSession(session: SessionMetricEntity): Long = 1L
        override suspend fun closeSession(sessionId: Long, endTime: Long, isPassive: Boolean) {}
        override fun getAllSessions(): Flow<List<SessionMetricEntity>> = MutableStateFlow(emptyList())
        override suspend fun clearAllSessions() {}
        override suspend fun insertSessionMetric(metric: SessionMetricEntity): Long = 1L
        override suspend fun updateSessionMetric(metric: SessionMetricEntity) {}
        override fun getAllSessionMetrics(): Flow<List<SessionMetricEntity>> = MutableStateFlow(emptyList())
        override fun getSessionMetricsForPackage(packageName: String): Flow<List<SessionMetricEntity>> =
            MutableStateFlow(emptyList())

        override suspend fun insertPhrases(phrases: List<MindWanderingPhraseEntity>) {
            this.phrases.value = this.phrases.value + phrases
        }

        override fun getAllCachedPhrases(): Flow<List<MindWanderingPhraseEntity>> = phrases
        override suspend fun markPhraseShown(phraseId: Long, shownAt: Long) {}
        override suspend fun clearCachedPhrases() {
            phrases.value = emptyList()
        }

        override suspend fun insertInterventionEvent(event: InterventionEventEntity): Long = 1L
        override fun getOutcomeCounts(): Flow<List<WellbeingDao.OutcomeCountRow>> = MutableStateFlow(emptyList())
    }

    private fun createFakePrefs(): OnboardingPreferences {
        val map = mutableMapOf<String, Any?>()
        val listeners = mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>()
        lateinit var prefs: SharedPreferences
        val editor = object : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            override fun putString(key: String, value: String?): SharedPreferences.Editor { pending[key] = value; return this }
            override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = this
            override fun putInt(key: String, value: Int): SharedPreferences.Editor { pending[key] = value; return this }
            override fun putLong(key: String, value: Long): SharedPreferences.Editor { pending[key] = value; return this }
            override fun putFloat(key: String, value: Float): SharedPreferences.Editor { pending[key] = value; return this }
            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor { pending[key] = value; return this }
            override fun remove(key: String): SharedPreferences.Editor { pending.remove(key); map.remove(key); return this }
            override fun clear(): SharedPreferences.Editor { pending.clear(); map.clear(); return this }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                map.putAll(pending)
                val keys = pending.keys.toList()
                pending.clear()
                keys.forEach { key -> listeners.toList().forEach { it.onSharedPreferenceChanged(prefs, key) } }
            }
        }
        prefs = object : SharedPreferences {
            override fun getAll(): MutableMap<String, *> = map
            override fun getString(key: String, defValue: String?): String? = map[key] as? String ?: defValue
            override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = defValues
            override fun getInt(key: String, defValue: Int): Int = map[key] as? Int ?: defValue
            override fun getLong(key: String, defValue: Long): Long = map[key] as? Long ?: defValue
            override fun getFloat(key: String, defValue: Float): Float = map[key] as? Float ?: defValue
            override fun getBoolean(key: String, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
            override fun contains(key: String): Boolean = map.containsKey(key)
            override fun edit(): SharedPreferences.Editor = editor
            override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
                listeners.add(listener)
            }
            override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
                listeners.remove(listener)
            }
        }
        return OnboardingPreferences(prefs)
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun saveMacroInterests_rejectedWhenNotRequested() = runTest(testDispatcher) {
        val dao = FakeDao()
        val prefs = createFakePrefs()
        val vm = MainViewModel(WellbeingRepository(dao, GdprZipParser()), onboardingPrefs = prefs)
        advanceUntilIdle()

        val result = vm.saveMacroInterests(listOf("Ciclismo", "Cucina"))
        assertTrue(result is BatchValidationResult.TooFew)
        assertTrue(dao.interests.value.isEmpty())
    }

    @Test
    fun saveMacroInterests_inWaitingEmailSavesAndKeepsWaitingStatus() = runTest(testDispatcher) {
        val dao = FakeDao()
        val prefs = createFakePrefs()
        prefs.markRequestWaiting(1000L)
        val vm = MainViewModel(WellbeingRepository(dao, GdprZipParser()), onboardingPrefs = prefs)
        advanceUntilIdle()

        val result = vm.saveMacroInterests(listOf("Ciclismo", "Fotografia analogica", "Cucina"))
        advanceUntilIdle()

        assertTrue(result is BatchValidationResult.Valid)
        assertEquals(ExportRequestStatus.WAITING_EMAIL, vm.exportRequestStatus.value)
        assertEquals(listOf("Ciclismo", "Fotografia analogica", "Cucina"), dao.interests.value.map { it.topic })

        // Cap is 10 in WAITING_EMAIL
        val elevenResult = vm.saveMacroInterests((1..11).map { "Tema $it" })
        assertEquals(BatchValidationResult.TooMany(10), elevenResult)
    }

    @Test
    fun saveMacroInterests_inCompletedAllowsUpTo15AndPreservesLocations() = runTest(testDispatcher) {
        val dao = FakeDao()
        dao.interests.value = listOf(
            UserInterestEntity(category = InterestCompactor.CATEGORY_MACRO_INTEREST, topic = "Old", extractedAt = 100L),
            UserInterestEntity(category = InterestCompactor.CATEGORY_LOCATION, topic = "Bologna", extractedAt = 99L)
        )
        val prefs = createFakePrefs()
        prefs.markCompleted()
        val vm = MainViewModel(WellbeingRepository(dao, GdprZipParser()), onboardingPrefs = prefs)
        advanceUntilIdle()

        val fifteen = (1..15).map { "GDPR Topic $it" }
        val result = vm.saveMacroInterests(fifteen)
        advanceUntilIdle()

        assertTrue(result is BatchValidationResult.Valid)
        assertEquals(ExportRequestStatus.COMPLETED, vm.exportRequestStatus.value)
        assertTrue(dao.interests.value.any { it.category == InterestCompactor.CATEGORY_LOCATION && it.topic == "Bologna" })
        assertEquals(16, dao.interests.value.size)
    }

    @Test
    fun reconcileInitialState_resetsCompletedToNotRequestedWhenRoomIsEmpty() = runTest(testDispatcher) {
        val dao = FakeDao()
        val prefs = createFakePrefs()
        prefs.markCompleted()
        val vm = MainViewModel(WellbeingRepository(dao, GdprZipParser()), onboardingPrefs = prefs)
        advanceUntilIdle()

        assertEquals(ExportRequestStatus.NOT_REQUESTED, vm.exportRequestStatus.value)
        assertEquals(ExportRequestStatus.NOT_REQUESTED, prefs.exportRequestStatus)
    }

    @Test
    fun clearInterests_wipesDbAndResetsToNotRequested() = runTest(testDispatcher) {
        val dao = FakeDao()
        val prefs = createFakePrefs()
        prefs.markRequestWaiting(1000L)
        val vm = MainViewModel(WellbeingRepository(dao, GdprZipParser()), onboardingPrefs = prefs)
        advanceUntilIdle()

        vm.saveMacroInterests(listOf("Ciclismo", "Cucina"))
        advanceUntilIdle()
        assertEquals(2, dao.interests.value.size)

        vm.clearInterests()
        advanceUntilIdle()

        assertTrue(dao.interests.value.isEmpty())
        assertEquals(ExportRequestStatus.NOT_REQUESTED, vm.exportRequestStatus.value)
    }
}

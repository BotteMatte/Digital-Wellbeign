package com.example.digitalwellbeign.data.repository

import com.example.digitalwellbeign.data.local.InterventionEventEntity
import com.example.digitalwellbeign.data.local.MindWanderingPhraseEntity
import com.example.digitalwellbeign.data.local.SessionMetricEntity
import com.example.digitalwellbeign.data.local.UserInterestEntity
import com.example.digitalwellbeign.data.local.WellbeingDao
import com.example.digitalwellbeign.data.parser.GdprZipParser
import com.example.digitalwellbeign.data.parser.InterestCompactor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WellbeingRepositoryImportTest {

    private class FakeWellbeingDao : WellbeingDao {
        val interests = MutableStateFlow<List<UserInterestEntity>>(emptyList())
        val phrases = MutableStateFlow<List<MindWanderingPhraseEntity>>(emptyList())

        override suspend fun insertInterests(interests: List<UserInterestEntity>) {
            val existingKeys = this.interests.value.map { it.category to it.topic }.toSet()
            val toAdd = interests.filter { (it.category to it.topic) !in existingKeys }
            this.interests.value = this.interests.value + toAdd
        }

        override fun getAllInterests(): Flow<List<UserInterestEntity>> =
            interests.map { list ->
                list.filter { it.category != InterestCompactor.CATEGORY_SECONDARY_LOCATION }
                    .sortedWith(
                        compareBy<UserInterestEntity> {
                            if (it.category == InterestCompactor.CATEGORY_LOCATION) 1 else 0
                        }.thenByDescending { it.extractedAt }.thenBy { it.topic }
                    )
            }

        override fun getLocationsOfInterest(): Flow<List<UserInterestEntity>> =
            interests.map { list -> list.filter { it.category == InterestCompactor.CATEGORY_LOCATION } }

        override suspend fun getInterestsCount(): Int = interests.value.size

        override suspend fun getTopMacroInterestsOnce(limit: Int): List<UserInterestEntity> =
            interests.value
                .filter {
                    it.category != InterestCompactor.CATEGORY_LOCATION &&
                        it.category != InterestCompactor.CATEGORY_SECONDARY_LOCATION
                }
                .sortedWith(compareByDescending<UserInterestEntity> { it.extractedAt }.thenBy { it.topic })
                .take(limit)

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
            val existingTexts = this.phrases.value.map { it.text }.toSet()
            this.phrases.value = this.phrases.value + phrases.filter { it.text !in existingTexts }
        }

        override fun getAllCachedPhrases(): Flow<List<MindWanderingPhraseEntity>> = phrases
        override suspend fun markPhraseShown(phraseId: Long, shownAt: Long) {}
        override suspend fun clearCachedPhrases() {
            phrases.value = emptyList()
        }

        override suspend fun insertInterventionEvent(event: InterventionEventEntity): Long = 1L
        override fun getOutcomeCounts(): Flow<List<WellbeingDao.OutcomeCountRow>> = MutableStateFlow(emptyList())
    }

    @Test
    fun replaceAllInterestsAndClearPhrases_wipesOldInterestsAndPhrases() = runTest {
        val dao = FakeWellbeingDao()
        val repo = WellbeingRepository(dao, GdprZipParser())

        dao.insertInterests(
            listOf(
                UserInterestEntity(category = InterestCompactor.CATEGORY_MACRO_INTEREST, topic = "Manuale 1", extractedAt = 100L),
                UserInterestEntity(category = InterestCompactor.CATEGORY_MACRO_INTEREST, topic = "Manuale 2", extractedAt = 99L)
            )
        )
        dao.insertPhrases(
            listOf(
                MindWanderingPhraseEntity(
                    text = "Vecchia frase manuale di esempio",
                    timeSlot = "ANY",
                    sourceTopic = "Manuale 1",
                    lastShownAt = 0L,
                    shownCount = 0,
                    createdAt = 100L
                )
            )
        )

        repo.replaceAllInterestsAndClearPhrases(
            listOf(
                UserInterestEntity(category = InterestCompactor.CATEGORY_MACRO_INTEREST, topic = "GDPR Topic", extractedAt = 200L),
                UserInterestEntity(category = InterestCompactor.CATEGORY_LOCATION, topic = "Bologna", extractedAt = 199L)
            )
        )

        assertEquals(2, dao.interests.value.size)
        assertTrue(dao.interests.value.any { it.topic == "GDPR Topic" })
        assertTrue(dao.interests.value.any { it.topic == "Bologna" })
        assertTrue(dao.phrases.value.isEmpty())
    }

    @Test
    fun replaceMacroInterestsAndClearPhrases_preservesLocationsAndClearsPhrases() = runTest {
        val dao = FakeWellbeingDao()
        val repo = WellbeingRepository(dao, GdprZipParser())

        dao.insertInterests(
            listOf(
                UserInterestEntity(category = InterestCompactor.CATEGORY_MACRO_INTEREST, topic = "Vecchio", extractedAt = 100L),
                UserInterestEntity(category = InterestCompactor.CATEGORY_LOCATION, topic = "Bologna", extractedAt = 99L),
                UserInterestEntity(category = InterestCompactor.CATEGORY_SECONDARY_LOCATION, topic = "Modena", extractedAt = 98L)
            )
        )
        dao.insertPhrases(
            listOf(
                MindWanderingPhraseEntity(
                    text = "Frase da invalidare su edit",
                    timeSlot = "DAY",
                    sourceTopic = "Vecchio",
                    lastShownAt = 0L,
                    shownCount = 0,
                    createdAt = 100L
                )
            )
        )

        repo.replaceMacroInterestsAndClearPhrases(
            listOf(
                UserInterestEntity(category = InterestCompactor.CATEGORY_MACRO_INTEREST, topic = "Nuovo 1", extractedAt = 200L),
                UserInterestEntity(category = InterestCompactor.CATEGORY_MACRO_INTEREST, topic = "Nuovo 2", extractedAt = 199L)
            )
        )

        val topics = dao.interests.value.map { it.topic }.toSet()
        assertEquals(setOf("Nuovo 1", "Nuovo 2", "Bologna", "Modena"), topics)
        assertTrue(dao.phrases.value.isEmpty())
    }

    @Test
    fun replaceCachedPhrasesIfProfileMatches_abortsWhenProfileChangedMidFlight() = runTest {
        val dao = FakeWellbeingDao()
        dao.insertInterests(
            listOf(
                UserInterestEntity(category = InterestCompactor.CATEGORY_MACRO_INTEREST, topic = "GDPR 1", extractedAt = 200L),
                UserInterestEntity(category = InterestCompactor.CATEGORY_LOCATION, topic = "Bologna", extractedAt = 199L)
            )
        )

        val staleManualPhrases = listOf(
            MindWanderingPhraseEntity(
                text = "Frase stale da profilo manuale",
                timeSlot = "ANY",
                sourceTopic = "Manuale 1",
                lastShownAt = 0L,
                shownCount = 0,
                createdAt = 201L
            )
        )

        // Worker started when profile was ["Manuale 1"], hasLocation = false -> MUST ABORT
        val staleResult = dao.replaceCachedPhrasesIfProfileMatches(
            phrases = staleManualPhrases,
            expectedMacroTopics = listOf("Manuale 1"),
            expectedHasLocation = false
        )
        assertFalse(staleResult)
        assertTrue(dao.phrases.value.isEmpty())

        // Matching snapshot -> MUST COMMIT
        val freshGdprPhrases = listOf(
            MindWanderingPhraseEntity(
                text = "Frase nuova da profilo GDPR",
                timeSlot = "DAY",
                sourceTopic = "GDPR 1",
                lastShownAt = 0L,
                shownCount = 0,
                createdAt = 202L
            )
        )
        val freshResult = dao.replaceCachedPhrasesIfProfileMatches(
            phrases = freshGdprPhrases,
            expectedMacroTopics = listOf("GDPR 1"),
            expectedHasLocation = true
        )
        assertTrue(freshResult)
        assertEquals(1, dao.phrases.value.size)
        assertEquals("Frase nuova da profilo GDPR", dao.phrases.value.first().text)
    }
}

package com.example.digitalwellbeign.data.telemetry

import com.example.digitalwellbeign.data.local.MindWanderingPhraseEntity
import com.example.digitalwellbeign.data.local.UserInterestEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset

class PhraseSelectorTest {

    private fun fixedClock(hour: Int, minute: Int = 0): Clock {
        val instant = Instant.parse(
            "2026-11-27T${hour.toString().padStart(2, '0')}:${minute.toString().padStart(2, '0')}:00Z"
        )
        return Clock.fixed(instant, ZoneOffset.UTC)
    }

    @Test
    fun resolvesHalfOpenDayAndNightBoundariesAccurately() {
        assertEquals(TimeSlot.NIGHT, resolveTimeSlot(LocalTime.of(0, 0, 0)))
        assertEquals(TimeSlot.NIGHT, resolveTimeSlot(LocalTime.of(7, 59, 59)))
        assertEquals(TimeSlot.DAY, resolveTimeSlot(LocalTime.of(8, 0, 0)))
        assertEquals(TimeSlot.DAY, resolveTimeSlot(LocalTime.of(19, 59, 59)))
        assertEquals(TimeSlot.NIGHT, resolveTimeSlot(LocalTime.of(20, 0, 0)))
        assertEquals(TimeSlot.NIGHT, resolveTimeSlot(LocalTime.of(23, 59, 59)))
    }

    @Test
    fun selectsLeastRecentlyShownMatchingSlotWithIdTieBreakAndHydratesPlace() {
        val selector = PhraseSelector(clock = fixedClock(14, 0))
        val phrases = listOf(
            MindWanderingPhraseEntity(id = 2, text = "Frase giorno 2", timeSlot = "DAY", sourceTopic = "Bici", lastShownAt = 100L, shownCount = 1, createdAt = 1L),
            MindWanderingPhraseEntity(id = 3, text = "Giro vicino a {place}?", timeSlot = "DAY", sourceTopic = "Bici", lastShownAt = 0L, shownCount = 0, createdAt = 1L),
            MindWanderingPhraseEntity(id = 1, text = "Frase notte", timeSlot = "NIGHT", sourceTopic = "Bici", lastShownAt = 0L, shownCount = 0, createdAt = 1L)
        )
        val locations = listOf(
            UserInterestEntity(id = 10, category = "Luogo di Interesse", topic = "Rimini", extractedAt = 100L),
            UserInterestEntity(id = 11, category = "Luogo di Interesse", topic = "Bologna", extractedAt = 90L)
        )

        val selected1 = selector.select(phrases, emptyList(), locations)
        assertEquals(3L, selected1.phraseId)
        assertEquals(PhraseSelector.SOURCE_GEMINI, selected1.phraseSource)
        assertEquals("DAY", selected1.timeSlot)
        assertEquals("Giro vicino a Rimini?", selected1.text)

        val selected2 = selector.select(phrases, emptyList(), locations)
        assertEquals("Giro vicino a Bologna?", selected2.text)
    }

    @Test
    fun excludesPlacePhrasesAcrossAllTiersWhenLocationsEmpty() {
        val selector = PhraseSelector(clock = fixedClock(10, 0))
        val phrases = listOf(
            MindWanderingPhraseEntity(id = 1, text = "Giro vicino a {place}?", timeSlot = "DAY", sourceTopic = "Bici", lastShownAt = 0L, shownCount = 0, createdAt = 1L),
            MindWanderingPhraseEntity(id = 2, text = "Altro posto vicino a {place}?", timeSlot = "NIGHT", sourceTopic = "Bici", lastShownAt = 0L, shownCount = 0, createdAt = 1L)
        )
        val macro = listOf(UserInterestEntity(id = 1, category = "Sport", topic = "Ciclismo", extractedAt = 100L))

        val selected = selector.select(phrases, macro, emptyList())
        assertNull(selected.phraseId)
        assertEquals(PhraseSelector.SOURCE_FALLBACK, selected.phraseSource)
        assertFalse(selected.text.contains("{place}"))
        assertTrue(selected.text.isNotBlank())
    }
}

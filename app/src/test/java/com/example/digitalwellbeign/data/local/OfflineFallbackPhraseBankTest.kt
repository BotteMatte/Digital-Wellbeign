package com.example.digitalwellbeign.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineFallbackPhraseBankTest {

    @Test
    fun bankContainsExactEightTemplatesPerSlot() {
        assertEquals(24, OfflineFallbackPhraseBank.TEMPLATES.size)
        assertEquals(8, OfflineFallbackPhraseBank.TEMPLATES.count { it.timeSlot == OfflineFallbackPhraseBank.SLOT_DAY })
        assertEquals(8, OfflineFallbackPhraseBank.TEMPLATES.count { it.timeSlot == OfflineFallbackPhraseBank.SLOT_NIGHT })
        assertEquals(8, OfflineFallbackPhraseBank.TEMPLATES.count { it.timeSlot == OfflineFallbackPhraseBank.SLOT_ANY })
    }

    @Test
    fun hydratesTopicAndLocationWithZeroUnresolvedTokens() {
        val seen = mutableSetOf<String>()
        for (i in 0 until 20) {
            val dayPhrase = OfflineFallbackPhraseBank.selectFallback(
                slot = OfflineFallbackPhraseBank.SLOT_DAY,
                topic = "Ciclismo",
                location = "Rimini",
                cursorIndex = i
            )
            assertFalse("Unresolved token in: $dayPhrase", dayPhrase.contains("{"))
            assertFalse("Unresolved token in: $dayPhrase", dayPhrase.contains("}"))
            seen.add(dayPhrase)
        }
        assertTrue("Expected rotation across multiple templates", seen.size >= 5)
    }

    @Test
    fun handlesNullTopicAndNullLocationWithoutLeakingPlaceholders() {
        for (slot in listOf(OfflineFallbackPhraseBank.SLOT_DAY, OfflineFallbackPhraseBank.SLOT_NIGHT)) {
            val first = OfflineFallbackPhraseBank.selectFallback(slot, null, null, 0)
            val second = OfflineFallbackPhraseBank.selectFallback(slot, null, null, 1)
            assertTrue(first.isNotBlank())
            assertFalse(first.contains("{"))
            assertFalse(second.contains("{"))
            assertNotEquals(first, second)
        }
    }
}

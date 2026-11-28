package com.example.digitalwellbeign.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhraseBatchValidatorTest {

    private val validator = PhraseBatchValidator()

    @Test
    fun acceptsValidCleanedBatchAndDeduplicates() {
        val raw = listOf(
            RawPhraseCandidate("  \"Fai un giro in bici oggi pomeriggio?\"  ", "day", "Ciclismo"),
            RawPhraseCandidate("*Fai un giro in bici oggi pomeriggio?*", "DAY", "Ciclismo"), // duplicate
            RawPhraseCandidate("Quale percorso in bici vorresti\npianificare domani?", "NIGHT", "Ciclismo"),
            RawPhraseCandidate("Qual è la salita più bella vicino a {place}?", "ANY", ""),
            RawPhraseCandidate("Troppo corta", "DAY", "Ciclismo"), // < 15 chars
            RawPhraseCandidate("A".repeat(161), "DAY", "Ciclismo"), // > 160 chars
            RawPhraseCandidate("Guarda https://example.com per idee nuove", "DAY", "Ciclismo"), // URL
            RawPhraseCandidate("Slot non valido per questa frase lunga", "MORNING", "Ciclismo") // bad slot
        )

        val result = validator.validate(raw, allowPlaceSlot = true)
        assertEquals(3, result.accepted.size)
        assertEquals(5, result.rejectedCount)
        assertEquals("Fai un giro in bici oggi pomeriggio?", result.accepted[0].text)
        assertEquals("DAY", result.accepted[0].timeSlot)
        assertEquals("Quale percorso in bici vorresti pianificare domani?", result.accepted[1].text)
        assertEquals("Generale", result.accepted[2].sourceTopic)
    }

    @Test
    fun rejectsDisallowedOrMalformedPlaceholders() {
        val raw = listOf(
            RawPhraseCandidate("Esplora un bel percorso vicino a {place} oggi.", "DAY", "Ciclismo"),
            RawPhraseCandidate("Esplora {city} e scopri nuovi sentieri.", "DAY", "Ciclismo"),
            RawPhraseCandidate("Doppio {place} e {place} non valido.", "DAY", "Ciclismo"),
            RawPhraseCandidate("Parentesi sbilanciata {place oggi.", "DAY", "Ciclismo"),
            RawPhraseCandidate("Una frase valida senza alcun segnaposto 1.", "DAY", "Ciclismo"),
            RawPhraseCandidate("Una frase valida senza alcun segnaposto 2.", "NIGHT", "Ciclismo"),
            RawPhraseCandidate("Una frase valida senza alcun segnaposto 3.", "ANY", "Ciclismo")
        )

        val resultNoPlace = validator.validate(raw, allowPlaceSlot = false)
        assertEquals(3, resultNoPlace.accepted.size)
        assertEquals(4, resultNoPlace.rejectedCount)
        assertTrue(resultNoPlace.accepted.none { it.text.contains("{") })
    }

    @Test
    fun returnsEmptyWhenFewerThanMinAcceptedSurvive() {
        val raw = listOf(
            RawPhraseCandidate("Frase valida numero uno abbastanza lunga.", "DAY", "Ciclismo"),
            RawPhraseCandidate("Frase valida numero due abbastanza lunga.", "NIGHT", "Ciclismo")
        )
        val result = validator.validate(raw, allowPlaceSlot = false, minAccepted = 3)
        assertTrue(result.accepted.isEmpty())
        assertEquals(2, result.rejectedCount)
    }
}

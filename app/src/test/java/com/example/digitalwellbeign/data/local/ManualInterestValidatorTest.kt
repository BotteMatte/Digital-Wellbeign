package com.example.digitalwellbeign.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualInterestValidatorTest {

    @Test
    fun normalizeTopic_trimsAndCollapsesWhitespaceAndControlChars() {
        assertEquals("Giochi da tavolo", ManualInterestValidator.normalizeTopic("  Giochi   da\t\ntavolo  "))
        assertEquals("Fotografia analogica", ManualInterestValidator.normalizeTopic("\r\nFotografia   analogica\u0007"))
        assertEquals("", ManualInterestValidator.normalizeTopic("   \t\n  "))
    }

    @Test
    fun validateCandidate_rejectsEmptyShortLongAndBraces() {
        assertEquals(
            TopicValidationResult.Empty,
            ManualInterestValidator.validateCandidate("   ", emptyList(), 10)
        )
        assertEquals(
            TopicValidationResult.TooShort,
            ManualInterestValidator.validateCandidate("a", emptyList(), 10)
        )
        assertEquals(
            TopicValidationResult.Valid("AI"),
            ManualInterestValidator.validateCandidate(" AI ", emptyList(), 10)
        )
        val sixtyChars = "a".repeat(60)
        assertEquals(
            TopicValidationResult.Valid(sixtyChars),
            ManualInterestValidator.validateCandidate(sixtyChars, emptyList(), 10)
        )
        val sixtyOneChars = "a".repeat(61)
        assertEquals(
            TopicValidationResult.TooLong,
            ManualInterestValidator.validateCandidate(sixtyOneChars, emptyList(), 10)
        )
        assertEquals(
            TopicValidationResult.InvalidCharacters,
            ManualInterestValidator.validateCandidate("C++ {templates}", emptyList(), 10)
        )
        assertEquals(
            TopicValidationResult.InvalidCharacters,
            ManualInterestValidator.validateCandidate("test}x", emptyList(), 10)
        )
    }

    @Test
    fun validateCandidate_rejectsCaseInsensitiveDuplicate() {
        val existing = listOf("Ciclismo", "Fotografia analogica")
        assertEquals(
            TopicValidationResult.Duplicate,
            ManualInterestValidator.validateCandidate("ciclismo", existing, 10)
        )
        assertEquals(
            TopicValidationResult.Duplicate,
            ManualInterestValidator.validateCandidate("  FOTOGRAFIA   ANALOGICA ", existing, 10)
        )
    }

    @Test
    fun validateCandidate_allowsInlineEditAtFullCapacity() {
        val tenTopics = (1..10).map { "Interesse $it" }
        assertEquals(
            TopicValidationResult.LimitReached,
            ManualInterestValidator.validateCandidate("Nuovo interesse", tenTopics, 10)
        )
        assertEquals(
            TopicValidationResult.Valid("Interesse 1 modificato"),
            ManualInterestValidator.validateCandidate(
                raw = "  Interesse 1 modificato  ",
                existingTopics = tenTopics,
                maxCount = 10,
                excludeIndex = 0
            )
        )
        assertEquals(
            TopicValidationResult.Valid("Interesse 1"),
            ManualInterestValidator.validateCandidate(
                raw = "Interesse 1",
                existingTopics = tenTopics,
                maxCount = 10,
                excludeIndex = 0
            )
        )
        assertEquals(
            TopicValidationResult.Duplicate,
            ManualInterestValidator.validateCandidate(
                raw = "interesse 2",
                existingTopics = tenTopics,
                maxCount = 10,
                excludeIndex = 0
            )
        )

        val fifteenTopics = (1..15).map { "Topic $it" }
        assertEquals(
            TopicValidationResult.Valid("Topic 15 aggiornato"),
            ManualInterestValidator.validateCandidate(
                raw = "Topic 15 aggiornato",
                existingTopics = fifteenTopics,
                maxCount = 15,
                excludeIndex = 14
            )
        )
    }

    @Test
    fun validateBatch_checksBoundsAndDuplicates() {
        assertEquals(
            BatchValidationResult.TooFew(2),
            ManualInterestValidator.validateBatch(emptyList(), 2, 10)
        )
        assertEquals(
            BatchValidationResult.TooFew(2),
            ManualInterestValidator.validateBatch(listOf("Ciclismo"), 2, 10)
        )

        val validTwo = ManualInterestValidator.validateBatch(listOf("  Ciclismo ", "Cucina\titaliana"), 2, 10)
        assertEquals(
            BatchValidationResult.Valid(listOf("Ciclismo", "Cucina italiana")),
            validTwo
        )

        val eleven = (1..11).map { "Tema $it" }
        assertEquals(
            BatchValidationResult.TooMany(10),
            ManualInterestValidator.validateBatch(eleven, 2, 10)
        )
        assertTrue(
            ManualInterestValidator.validateBatch((1..15).map { "Tema $it" }, 2, 15) is BatchValidationResult.Valid
        )
        assertEquals(
            BatchValidationResult.TooMany(15),
            ManualInterestValidator.validateBatch((1..16).map { "Tema $it" }, 2, 15)
        )

        assertEquals(
            BatchValidationResult.InvalidTopic(1, TopicValidationResult.Duplicate),
            ManualInterestValidator.validateBatch(listOf("Yoga", "yoga"), 2, 10)
        )
        assertEquals(
            BatchValidationResult.InvalidTopic(1, TopicValidationResult.TooShort),
            ManualInterestValidator.validateBatch(listOf("Yoga", "x"), 2, 10)
        )
    }
}

package com.example.digitalwellbeign.data.remote

import java.util.Locale

data class RawPhraseCandidate(
    val text: String?,
    val timeSlot: String?,
    val topic: String?
)

data class ValidatedPhrase(
    val text: String,
    val timeSlot: String,
    val sourceTopic: String
)

data class ValidationResult(
    val accepted: List<ValidatedPhrase>,
    val rejectedCount: Int
)

/**
 * Pure-JVM ingestion gate for Gemini phrase batches.
 * Strips stray markdown/quotes/control chars, enforces length bounds, validates `DAY|NIGHT|ANY`,
 * prevents malformed or disallowed `{place}` placeholders, and deduplicates candidates.
 */
class PhraseBatchValidator {

    companion object {
        const val MIN_LENGTH = 15
        const val MAX_LENGTH = 160
        const val DEFAULT_MIN_ACCEPTED = 3
        const val PLACE_TOKEN = "{place}"
        private val VALID_SLOTS = setOf("DAY", "NIGHT", "ANY")
        private val CONTROL_AND_WHITESPACE_REGEX = Regex("[\\p{Cntrl}\\s]+")
        private val URL_REGEX = Regex("https?://", RegexOption.IGNORE_CASE)
        private val ANY_BRACE_TOKEN_REGEX = Regex("\\{[^}]*\\}")
    }

    fun validate(
        raw: List<RawPhraseCandidate>,
        allowPlaceSlot: Boolean,
        minAccepted: Int = DEFAULT_MIN_ACCEPTED
    ): ValidationResult {
        val accepted = mutableListOf<ValidatedPhrase>()
        val seenNormalized = mutableSetOf<String>()
        var rejected = 0

        for (candidate in raw) {
            val cleanedText = sanitizeText(candidate.text)
            val slot = candidate.timeSlot?.trim()?.uppercase(Locale.ROOT)
            if (cleanedText == null || slot == null || slot !in VALID_SLOTS) {
                rejected++
                continue
            }
            if (cleanedText.length !in MIN_LENGTH..MAX_LENGTH) {
                rejected++
                continue
            }
            if (URL_REGEX.containsMatchIn(cleanedText)) {
                rejected++
                continue
            }
            if (!hasValidPlaceholders(cleanedText, allowPlaceSlot)) {
                rejected++
                continue
            }

            val dedupeKey = cleanedText.lowercase(Locale.ITALIAN)
            if (!seenNormalized.add(dedupeKey)) {
                rejected++
                continue
            }

            val cleanedTopic = sanitizeTopic(candidate.topic)
            accepted.add(
                ValidatedPhrase(
                    text = cleanedText,
                    timeSlot = slot,
                    sourceTopic = cleanedTopic
                )
            )
        }

        if (accepted.size < minAccepted) {
            return ValidationResult(
                accepted = emptyList(),
                rejectedCount = raw.size
            )
        }

        return ValidationResult(
            accepted = accepted,
            rejectedCount = rejected
        )
    }

    private fun sanitizeText(raw: String?): String? {
        if (raw == null) return null
        val collapsed = CONTROL_AND_WHITESPACE_REGEX.replace(raw, " ").trim()
        val stripped = collapsed
            .trim('"', '\'', '`', '*')
            .trim()
        return stripped.takeIf { it.isNotEmpty() }
    }

    private fun sanitizeTopic(raw: String?): String {
        val collapsed = raw?.let { CONTROL_AND_WHITESPACE_REGEX.replace(it, " ").trim() }
        return collapsed?.takeIf { it.isNotEmpty() }?.take(60) ?: "Generale"
    }

    private fun hasValidPlaceholders(text: String, allowPlaceSlot: Boolean): Boolean {
        val matches = ANY_BRACE_TOKEN_REGEX.findAll(text).map { it.value }.toList()
        val withoutMatches = ANY_BRACE_TOKEN_REGEX.replace(text, "")
        // Reject unbalanced stray braces like "{place" or "place}"
        if (withoutMatches.contains('{') || withoutMatches.contains('}')) {
            return false
        }
        if (matches.isEmpty()) return true
        if (!allowPlaceSlot) return false
        return matches.size == 1 && matches[0] == PLACE_TOKEN
    }
}

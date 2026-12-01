package com.example.digitalwellbeign.data.local

import com.example.digitalwellbeign.data.parser.InterestCompactor
import java.util.Locale

sealed interface TopicValidationResult {
    data class Valid(val normalized: String) : TopicValidationResult
    data object Empty : TopicValidationResult
    data object TooShort : TopicValidationResult
    data object TooLong : TopicValidationResult
    data object InvalidCharacters : TopicValidationResult
    data object Duplicate : TopicValidationResult
    data object LimitReached : TopicValidationResult
}

sealed interface BatchValidationResult {
    data class Valid(val normalizedTopics: List<String>) : BatchValidationResult
    data class TooFew(val minCount: Int) : BatchValidationResult
    data class TooMany(val maxCount: Int) : BatchValidationResult
    data class InvalidTopic(val index: Int, val reason: TopicValidationResult) : BatchValidationResult
}

/**
 * Validatore puro per gli interessi inseriti o modificati manualmente dall'utente.
 * Nessuna dipendenza Android; coerente con la sanificazione di `PhraseBatchValidator`.
 */
object ManualInterestValidator {

    const val MIN_INTERESTS = 2
    const val MAX_MANUAL_INTERESTS = 10
    const val MAX_GDPR_INTERESTS = InterestCompactor.MAX_MACRO_INTERESTS
    const val MIN_TOPIC_LENGTH = 2
    const val MAX_TOPIC_LENGTH = 60

    val CURATED_TOPICS: List<String> = listOf(
        "Ciclismo",
        "Fotografia",
        "Cucina",
        "Lettura",
        "Musica",
        "Cinema",
        "Trekking",
        "Fitness",
        "Viaggi",
        "Informatica",
        "Arte",
        "Giardinaggio",
        "Scrittura",
        "Yoga",
        "Calcio",
        "Giochi da tavolo",
        "Podcast",
        "Fai da te"
    )

    private val WHITESPACE_AND_CONTROL_REGEX = Regex("[\\p{Cntrl}\\s]+")

    fun normalizeTopic(raw: String): String {
        return raw.replace(WHITESPACE_AND_CONTROL_REGEX, " ").trim()
    }

    fun canonicalKey(topic: String): String {
        return normalizeTopic(topic).lowercase(Locale.ITALIAN)
    }

    fun validateCandidate(
        raw: String,
        existingTopics: List<String>,
        maxCount: Int,
        excludeIndex: Int? = null
    ): TopicValidationResult {
        val normalized = normalizeTopic(raw)
        if (normalized.isEmpty()) return TopicValidationResult.Empty
        if (normalized.contains('{') || normalized.contains('}')) {
            return TopicValidationResult.InvalidCharacters
        }
        if (normalized.length < MIN_TOPIC_LENGTH) return TopicValidationResult.TooShort
        if (normalized.length > MAX_TOPIC_LENGTH) return TopicValidationResult.TooLong

        val candidateKey = normalized.lowercase(Locale.ITALIAN)
        val hasDuplicate = existingTopics.withIndex().any { (idx, existing) ->
            idx != excludeIndex && canonicalKey(existing) == candidateKey
        }
        if (hasDuplicate) return TopicValidationResult.Duplicate

        if (excludeIndex == null && existingTopics.size >= maxCount) {
            return TopicValidationResult.LimitReached
        }

        return TopicValidationResult.Valid(normalized)
    }

    fun validateBatch(
        topics: List<String>,
        minCount: Int = MIN_INTERESTS,
        maxCount: Int = MAX_MANUAL_INTERESTS
    ): BatchValidationResult {
        val normalizedList = mutableListOf<String>()
        val seenKeys = mutableSetOf<String>()

        for ((index, raw) in topics.withIndex()) {
            val normalized = normalizeTopic(raw)
            if (normalized.isEmpty()) {
                return BatchValidationResult.InvalidTopic(index, TopicValidationResult.Empty)
            }
            if (normalized.contains('{') || normalized.contains('}')) {
                return BatchValidationResult.InvalidTopic(index, TopicValidationResult.InvalidCharacters)
            }
            if (normalized.length < MIN_TOPIC_LENGTH) {
                return BatchValidationResult.InvalidTopic(index, TopicValidationResult.TooShort)
            }
            if (normalized.length > MAX_TOPIC_LENGTH) {
                return BatchValidationResult.InvalidTopic(index, TopicValidationResult.TooLong)
            }
            val key = normalized.lowercase(Locale.ITALIAN)
            if (!seenKeys.add(key)) {
                return BatchValidationResult.InvalidTopic(index, TopicValidationResult.Duplicate)
            }
            normalizedList.add(normalized)
        }

        if (normalizedList.size < minCount) {
            return BatchValidationResult.TooFew(minCount)
        }
        if (normalizedList.size > maxCount) {
            return BatchValidationResult.TooMany(maxCount)
        }

        return BatchValidationResult.Valid(normalizedList)
    }
}

package com.example.digitalwellbeign.data.telemetry

import com.example.digitalwellbeign.data.local.MindWanderingPhraseEntity
import com.example.digitalwellbeign.data.local.OfflineFallbackPhraseBank
import com.example.digitalwellbeign.data.local.UserInterestEntity
import java.time.Clock
import java.time.LocalTime
import java.util.concurrent.atomic.AtomicInteger

enum class TimeSlot {
    DAY,
    NIGHT
}

data class SelectedPhrase(
    val text: String,
    val phraseId: Long?,
    val phraseSource: String,
    val timeSlot: String
)

/**
 * Resolves local time into half-open windows:
 * - `DAY`: `[08:00, 20:00)`
 * - `NIGHT`: `[20:00, 08:00)`
 */
fun resolveTimeSlot(now: LocalTime): TimeSlot {
    return if (now.hour in 8 until 20) TimeSlot.DAY else TimeSlot.NIGHT
}

/**
 * Pure-JVM `O(N)` (`N <= 24`, `< 1 ms`) selector running strictly on in-memory snapshots
 * with zero network or DB I/O. Hydrates `{place}` locally from `Luogo di Interesse` rows
 * and falls back deterministically to [OfflineFallbackPhraseBank] when cache is empty.
 */
class PhraseSelector(
    private val clock: Clock = Clock.systemDefaultZone()
) {

    companion object {
        const val SOURCE_GEMINI = "GEMINI"
        const val SOURCE_FALLBACK = "FALLBACK"
        private const val SLOT_ANY = "ANY"
        private const val PLACE_TOKEN = "{place}"
    }

    private val fallbackCursor = AtomicInteger(0)
    private val locationCursor = AtomicInteger(0)
    private val topicCursor = AtomicInteger(0)

    fun select(
        cachedPhrases: List<MindWanderingPhraseEntity>,
        macroInterests: List<UserInterestEntity>,
        locations: List<UserInterestEntity>
    ): SelectedPhrase {
        val currentSlot = resolveTimeSlot(LocalTime.now(clock))
        val hasLocations = locations.isNotEmpty()

        val eligible = cachedPhrases
            .filter { hasLocations || !it.text.contains(PLACE_TOKEN) }
            .sortedWith(
                compareBy<MindWanderingPhraseEntity>(
                    { it.lastShownAt },
                    { it.shownCount },
                    { it.id }
                )
            )

        // Tier 1: matching current time window or ANY
        val tier1 = eligible.firstOrNull {
            it.timeSlot == currentSlot.name || it.timeSlot == SLOT_ANY
        }
        // Tier 2: any eligible cached phrase
        val chosen = tier1 ?: eligible.firstOrNull()

        if (chosen != null) {
            val hydratedText = if (chosen.text.contains(PLACE_TOKEN) && hasLocations) {
                val loc = nextRotatedTopic(locations, locationCursor)
                chosen.text.replace(PLACE_TOKEN, loc)
            } else {
                chosen.text
            }
            return SelectedPhrase(
                text = hydratedText,
                phraseId = chosen.id,
                phraseSource = SOURCE_GEMINI,
                timeSlot = currentSlot.name
            )
        }

        // Tier 3: bundled Italian offline fallback bank
        val topic = if (macroInterests.isNotEmpty()) {
            nextRotatedTopic(macroInterests, topicCursor)
        } else {
            null
        }
        val location = if (hasLocations) {
            nextRotatedTopic(locations, locationCursor)
        } else {
            null
        }
        val fallbackText = OfflineFallbackPhraseBank.selectFallback(
            slot = currentSlot.name,
            topic = topic,
            location = location,
            cursorIndex = fallbackCursor.getAndIncrement()
        )
        return SelectedPhrase(
            text = fallbackText,
            phraseId = null,
            phraseSource = SOURCE_FALLBACK,
            timeSlot = currentSlot.name
        )
    }

    private fun nextRotatedTopic(items: List<UserInterestEntity>, cursor: AtomicInteger): String {
        val idx = Math.floorMod(cursor.getAndIncrement(), items.size)
        return items[idx].topic
    }
}

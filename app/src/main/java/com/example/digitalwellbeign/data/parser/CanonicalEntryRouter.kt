package com.example.digitalwellbeign.data.parser

import java.util.Locale

/**
 * Pure-JVM path normalizer, exclusion filter, shard index extractor, and entry classifier
 * for Instagram GDPR ZIP archives (Meta 2026 and legacy layouts, IT and EN).
 */
object CanonicalEntryRouter {

    /**
     * Supported Instagram JSON dataset types ordered by signal priority (ascending).
     * Explicit and active user signals are processed before bulky passive logs.
     */
    enum class EntryKind(val priorityOrdinal: Int) {
        SAVED_COLLECTIONS(0),
        SAVED_POSTS(1),
        WORD_SEARCHES(2),
        PROFILE_SEARCHES(3),
        LINK_HISTORY(4),
        EXPLICIT_TOPICS(5),
        LOCATIONS_PRIMARY(6),
        LOCATIONS_SECONDARY(7),
        INTERESTED_POSTS(8),
        LIKED_POSTS(9),
        FOLLOWING(10),
        ADVERTISERS(11),
        ADS_VIEWED(12),
        PASSIVE_VIEWS(13);

        val isLowPriorityPassive: Boolean
            get() = this == ADVERTISERS || this == ADS_VIEWED || this == PASSIVE_VIEWS
    }

    data class RoutedEntryInfo(
        val kind: EntryKind,
        val shardIndex: Int,
        val canonicalPath: String
    )

    private val EXCLUDED_DIRECTORY_SEGMENTS = setOf(
        "threads",
        "facebook",
        "messages",
        "media"
    )

    private val KNOWN_META_ROOTS = listOf(
        "your_instagram_activity/",
        "ads_information/",
        "connections/",
        "logged_information/",
        "personal_information/",
        "preferences/",
        "ads_and_content/",
        "likes/"
    )

    private val RELEVANT_TOPIC_KEYWORDS = listOf(
        "your_topics",
        "ads_interests",
        "recommended_topics"
    )

    private val EXCLUDED_FILENAME_SUBSTRINGS = listOf(
        "other_categories_used_to_reach_you",
        "hide_stor",
        "hidden_stor",
        "removed_sug",
        "dismissed_sug",
        "suggest",
        "favorit",
        "see_less",
        "ad_preferences",
        "liked_comments",
        "follower",
        "follow_request",
        "pending_follow",
        "recent_follow"
    )

    private val SHARD_SUFFIX_REGEX = Regex("""_([0-9]+)(?=\.json$)""")

    /**
     * Classifies a ZIP entry path into a [RoutedEntryInfo], or returns `null` if the entry
     * is irrelevant, excluded (e.g., Threads/Facebook/Messages/Media or noise files), or non-JSON.
     */
    fun classify(rawEntryPath: String): RoutedEntryInfo? {
        val normalizedRaw = rawEntryPath.replace('\\', '/').trimStart('/').lowercase(Locale.ROOT)
        if (!normalizedRaw.endsWith(".json")) return null

        val segments = normalizedRaw.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return null

        // Exclude forbidden product/media directories strictly on path-segment boundaries
        for (i in 0 until segments.lastIndex) {
            if (segments[i] in EXCLUDED_DIRECTORY_SEGMENTS) {
                return null
            }
        }

        // Strip optional top-level wrapper folder up to the first known Meta root
        val canonicalPath = stripOptionalWrapper(normalizedRaw)
        val fileName = segments.last()

        // Apply filename-only noise filters so parent directory "followers_and_following" never drops "following.json"
        if (EXCLUDED_FILENAME_SUBSTRINGS.any { fileName.contains(it) }) return null
        if (fileName.contains("not_interest") && !fileName.contains("interested_or_not_interested")) {
            return null
        }

        val shardMatch = SHARD_SUFFIX_REGEX.find(fileName)
        val shardIndex = shardMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        val baseFileName = if (shardMatch != null) {
            SHARD_SUFFIX_REGEX.replace(fileName, "")
        } else {
            fileName
        }

        val kind = when {
            baseFileName == "saved_collections.json" -> EntryKind.SAVED_COLLECTIONS
            baseFileName == "saved_posts.json" -> EntryKind.SAVED_POSTS
            baseFileName == "word_or_phrase_searches.json" -> EntryKind.WORD_SEARCHES
            baseFileName == "profile_searches.json" -> EntryKind.PROFILE_SEARCHES
            baseFileName == "link_history.json" -> EntryKind.LINK_HISTORY
            RELEVANT_TOPIC_KEYWORDS.any { baseFileName.contains(it) } -> EntryKind.EXPLICIT_TOPICS
            baseFileName == "profile_based_in.json" -> EntryKind.LOCATIONS_PRIMARY
            baseFileName == "locations_of_interest.json" -> EntryKind.LOCATIONS_SECONDARY
            baseFileName.contains("posts_you're_interested") ||
                    baseFileName.contains("posts_you_re_interested") -> EntryKind.INTERESTED_POSTS
            baseFileName == "liked_posts.json" -> EntryKind.LIKED_POSTS
            baseFileName == "following.json" -> EntryKind.FOLLOWING
            baseFileName.contains("advertisers_using_your_activity") -> EntryKind.ADVERTISERS
            baseFileName == "ads_viewed.json" -> EntryKind.ADS_VIEWED
            baseFileName == "posts_viewed.json" || baseFileName == "videos_watched.json" -> EntryKind.PASSIVE_VIEWS
            else -> null
        } ?: return null

        return RoutedEntryInfo(
            kind = kind,
            shardIndex = shardIndex,
            canonicalPath = canonicalPath
        )
    }

    private fun stripOptionalWrapper(normalizedPath: String): String {
        for (root in KNOWN_META_ROOTS) {
            val idx = normalizedPath.indexOf(root)
            if (idx >= 0 && (idx == 0 || normalizedPath[idx - 1] == '/')) {
                return normalizedPath.substring(idx)
            }
        }
        return normalizedPath
    }
}

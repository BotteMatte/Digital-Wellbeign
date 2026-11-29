package com.example.digitalwellbeign.data.parser

import com.example.digitalwellbeign.data.local.UserInterestEntity
import com.google.gson.JsonElement
import com.google.gson.JsonIOException
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.MalformedJsonException
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * Pure-JVM parser for Instagram / Meta GDPR ZIP archives.
 *
 * Uses random-access [ZipFile] Central Directory lookup via [CanonicalEntryRouter] and streaming
 * [JsonReader] parsing so irrelevant entries (media, messages, Threads) are never decompressed
 * and post entries stop inflating immediately once per-[CanonicalEntryRouter.EntryKind] caps are reached.
 */
class GdprZipParser(
    private val compactor: InterestCompactor = InterestCompactor()
) {

    companion object {
        const val CATEGORY_MACRO_INTEREST = InterestCompactor.CATEGORY_MACRO_INTEREST
        const val CATEGORY_SAVED_COLLECTION = InterestCompactor.CATEGORY_SAVED_COLLECTION
        const val CATEGORY_SAVED_HASHTAG = InterestCompactor.CATEGORY_SAVED_HASHTAG
        const val CATEGORY_INTERESTED_HASHTAG = InterestCompactor.CATEGORY_INTERESTED_HASHTAG
        const val CATEGORY_LIKED_HASHTAG = InterestCompactor.CATEGORY_LIKED_HASHTAG
        const val CATEGORY_LIKED_CREATOR = InterestCompactor.CATEGORY_LIKED_CREATOR
        const val CATEGORY_RICERCA = InterestCompactor.CATEGORY_RICERCA
        const val CATEGORY_PROFILO_CERCATO = InterestCompactor.CATEGORY_PROFILO_CERCATO
        const val CATEGORY_POST_SALVATO = InterestCompactor.CATEGORY_POST_SALVATO
        const val CATEGORY_LINK_VISITATO = InterestCompactor.CATEGORY_LINK_VISITATO
        const val CATEGORY_HASHTAG = InterestCompactor.CATEGORY_HASHTAG
        const val CATEGORY_BRAND_VISUALIZZATO = InterestCompactor.CATEGORY_BRAND_VISUALIZZATO
        const val CATEGORY_BRAND_AFFINE = InterestCompactor.CATEGORY_BRAND_AFFINE
        const val CATEGORY_ACCOUNT_SEGUITO = InterestCompactor.CATEGORY_ACCOUNT_SEGUITO
        const val CATEGORY_BRAND = InterestCompactor.CATEGORY_BRAND
        const val CATEGORY_LOCATION = InterestCompactor.CATEGORY_LOCATION
        const val CATEGORY_SECONDARY_LOCATION = InterestCompactor.CATEGORY_SECONDARY_LOCATION

        internal const val MAX_LIKED_POSTS_TO_STREAM = 1_500
        internal const val MAX_POSTS_PER_KIND = 5_000
        internal const val MAX_PASSIVE_VIEWS_TO_STREAM = 1_000
        internal const val MAX_SAVED_COLLECTIONS = 200
        internal const val MAX_SAVED_COLLECTION_POSTS = 5_000
        internal const val MAX_STRUCTURED_ITEMS_PER_KIND = 10_000
        internal const val MAX_CENTRAL_DIR_ENTRIES = 100_000
        internal const val MAX_DOM_ENTRY_BYTES = 8L * 1024L * 1024L
        internal const val MAX_GLOBAL_DECOMPRESSED_BYTES = 256L * 1024L * 1024L
        private const val IO_BUFFER_SIZE = 65_536

        private val IGNORED_LABELS = setOf(
            "ora", "data", "time", "date", "timestamp", "url", "uri", "href", "link",
            "azione", "action", "didascalia", "caption", "spiegazione sull'uso", "explanation",
            "tipo", "privacy", "feedback", "superficie", "origine"
        )

        private val NEGATIVE_FEEDBACK_KEYWORDS = listOf(
            "vedi meno", "non mi interessa", "see less", "not interested", "nascondi", "hide"
        )
    }

    private class EntryByteCapExceededException : IOException("Per-entry uncompressed byte cap exceeded")
    private class GlobalByteBudgetExceededException : IOException("Global decompressed byte budget exceeded")

    private class DecompressionBudget(val maxGlobalBytes: Long) {
        var totalBytesRead: Long = 0L
            private set

        fun consume(bytes: Long) {
            if (bytes <= 0L) return
            totalBytesRead += bytes
            if (totalBytesRead > maxGlobalBytes) {
                throw GlobalByteBudgetExceededException()
            }
        }
    }

    private class BoundedInputStream(
        input: InputStream,
        private val maxEntryBytes: Long?,
        private val globalBudget: DecompressionBudget
    ) : FilterInputStream(input) {
        private var entryBytesRead: Long = 0L

        override fun read(): Int {
            val b = super.read()
            if (b != -1) {
                recordBytes(1L)
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = super.read(b, off, len)
            if (count > 0) {
                recordBytes(count.toLong())
            }
            return count
        }

        private fun recordBytes(delta: Long) {
            entryBytesRead += delta
            if (maxEntryBytes != null && entryBytesRead > maxEntryBytes) {
                throw EntryByteCapExceededException()
            }
            globalBudget.consume(delta)
        }
    }

    private data class MatchedZipEntry(
        val zipEntry: ZipEntry,
        val routed: CanonicalEntryRouter.RoutedEntryInfo
    )

    /**
     * Parses an Instagram GDPR ZIP [file] via random-access [ZipFile] Central Directory lookup,
     * extracting and compacting the Top-15 Macro-Interests + Top-5 Locations of Interest.
     */
    fun parseInterestsFromFile(
        file: File,
        compressedSizeBytes: Long = file.length(),
        stageCopyMs: Long = 0L,
        isCancelled: () -> Boolean = { false }
    ): GdprImportResult {
        val startNs = System.nanoTime()
        val rawItems = mutableListOf<RawInterestItem>()
        val coOccurrences = mutableListOf<PostCoOccurrence>()
        val rawLinkTitles = mutableListOf<String>()
        val baseTimestamp = System.currentTimeMillis()
        val budget = DecompressionBudget(MAX_GLOBAL_DECOMPRESSED_BYTES)

        val matchedEntries = mutableListOf<MatchedZipEntry>()
        var totalEntries = 0
        var hasHtmlEntries = false
        var lookupMs = 0L
        var parseMs = 0L
        var failedEntries = 0
        var succeededEntries = 0

        val zipFile = try {
            ZipFile(file, Charsets.UTF_8)
        } catch (e: ZipException) {
            return GdprImportResult.CorruptArchive(e.message ?: "Invalid ZIP archive")
        } catch (e: IOException) {
            return GdprImportResult.ReadError(e.message ?: "Unable to open ZIP archive")
        }

        zipFile.use { zf ->
            val lookupStartNs = System.nanoTime()
            val entriesEnum = zf.entries()
            while (entriesEnum.hasMoreElements()) {
                if (isCancelled()) throw CancellationException("GDPR import cancelled")
                val entry = entriesEnum.nextElement()
                totalEntries++
                if (totalEntries > MAX_CENTRAL_DIR_ENTRIES) {
                    return GdprImportResult.CorruptArchive("ZIP archive exceeds maximum entry count ($MAX_CENTRAL_DIR_ENTRIES)")
                }
                if (entry.isDirectory) continue
                val lowerName = entry.name.lowercase(Locale.ROOT)
                if (lowerName.endsWith(".html") || lowerName.endsWith(".htm")) {
                    hasHtmlEntries = true
                    continue
                }
                val routed = CanonicalEntryRouter.classify(entry.name) ?: continue
                matchedEntries.add(MatchedZipEntry(entry, routed))
            }

            matchedEntries.sortWith(
                compareBy<MatchedZipEntry> { it.routed.kind.priorityOrdinal }
                    .thenBy { it.routed.shardIndex }
                    .thenBy { it.routed.canonicalPath }
            )
            lookupMs = (System.nanoTime() - lookupStartNs) / 1_000_000L

            if (matchedEntries.isEmpty()) {
                return GdprImportResult.UnsupportedOrEmptyArchive(hasHtmlEntries = hasHtmlEntries)
            }

            val parseStartNs = System.nanoTime()
            val remainingQuotaByKind = mutableMapOf<CanonicalEntryRouter.EntryKind, Int>()
            val remainingSavedCollectionPosts = intArrayOf(MAX_SAVED_COLLECTION_POSTS)

            for (matched in matchedEntries) {
                if (isCancelled()) throw CancellationException("GDPR import cancelled")

                val kind = matched.routed.kind
                val kindQuota = remainingQuotaByKind.getOrPut(kind) { defaultQuotaForKind(kind) }
                if (kindQuota <= 0) continue

                val perEntryCap: Long? = when (kind) {
                    CanonicalEntryRouter.EntryKind.ADVERTISERS,
                    CanonicalEntryRouter.EntryKind.LOCATIONS_PRIMARY,
                    CanonicalEntryRouter.EntryKind.LOCATIONS_SECONDARY -> MAX_DOM_ENTRY_BYTES
                    else -> null
                }

                try {
                    zf.getInputStream(matched.zipEntry).use { rawStream ->
                        val bounded = BoundedInputStream(
                            input = BufferedInputStream(rawStream, IO_BUFFER_SIZE),
                            maxEntryBytes = perEntryCap,
                            globalBudget = budget
                        )
                        val consumed = parseMatchedEntry(
                            kind = kind,
                            stream = bounded,
                            maxItems = kindQuota,
                            remainingCollectionPosts = remainingSavedCollectionPosts,
                            rawItems = rawItems,
                            coOccurrences = coOccurrences,
                            rawLinkTitles = rawLinkTitles
                        )
                        remainingQuotaByKind[kind] = (kindQuota - consumed).coerceAtLeast(0)
                        succeededEntries++
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Throwable) {
                    val rootCause = unwrapCause(e)
                    when {
                        rootCause is CancellationException -> throw rootCause
                        rootCause is GlobalByteBudgetExceededException -> {
                            if (kind.isLowPriorityPassive) {
                                // Graceful tail-shedding once high-priority signals have already been parsed
                                break
                            } else {
                                return GdprImportResult.CorruptArchive("Archive exceeded decompressed safety budget")
                            }
                        }
                        rootCause is ZipException -> {
                            return GdprImportResult.CorruptArchive(rootCause.message ?: "Corrupt ZIP entry")
                        }
                        rootCause is EntryByteCapExceededException ||
                                rootCause is MalformedJsonException ||
                                e is JsonParseException ||
                                rootCause is EOFException -> {
                            failedEntries++
                        }
                        rootCause is IOException -> {
                            return GdprImportResult.ReadError(rootCause.message ?: "I/O error reading ZIP entry")
                        }
                        else -> {
                            failedEntries++
                        }
                    }
                }
            }
            parseMs = (System.nanoTime() - parseStartNs) / 1_000_000L
        }

        if (matchedEntries.isNotEmpty() && succeededEntries == 0) {
            return GdprImportResult.CorruptArchive("All matched JSON entries failed to parse")
        }

        val compactorStartNs = System.nanoTime()
        val compacted = compactor.compactAndRank(
            rawItems = rawItems,
            baseTimestamp = baseTimestamp,
            coOccurrences = coOccurrences,
            rawLinkTitles = rawLinkTitles
        )
        val compactorMs = (System.nanoTime() - compactorStartNs) / 1_000_000L
        val totalMs = stageCopyMs + ((System.nanoTime() - startNs) / 1_000_000L)

        val telemetry = ImportTelemetry(
            compressedSizeBytes = compressedSizeBytes,
            stageCopyMs = stageCopyMs,
            entryLookupMs = lookupMs,
            parseMs = parseMs,
            compactorMs = compactorMs,
            totalMs = totalMs,
            matchedEntries = matchedEntries.size,
            skippedEntries = (totalEntries - matchedEntries.size).coerceAtLeast(0),
            failedEntries = failedEntries,
            decompressedBytesRead = budget.totalBytesRead
        )

        return GdprImportResult.Success(interests = compacted, telemetry = telemetry)
    }

    /**
     * Convenience pure-JVM entry point for tests or stream callers: stages [inputStream] to a temporary
     * file (deleted in `finally`) and delegates to [parseInterestsFromFile] so all callers exercise [ZipFile].
     */
    fun parseInterestsFromStream(inputStream: InputStream): List<UserInterestEntity> {
        val tempFile = File.createTempFile("gdpr_stream_", ".zip")
        return try {
            var written = 0L
            BufferedOutputStream(FileOutputStream(tempFile), IO_BUFFER_SIZE).use { out ->
                val buffer = ByteArray(IO_BUFFER_SIZE)
                var read: Int
                while (inputStream.read(buffer).also { read = it } != -1) {
                    out.write(buffer, 0, read)
                    written += read
                }
            }
            when (val result = parseInterestsFromFile(tempFile, compressedSizeBytes = written)) {
                is GdprImportResult.Success -> result.interests
                else -> emptyList()
            }
        } catch (_: Exception) {
            emptyList()
        } finally {
            tempFile.delete()
        }
    }

    fun normalizeTopic(rawTopic: String, category: String = CATEGORY_HASHTAG): String? {
        return compactor.normalizeSingleTopic(rawTopic, category)
    }

    fun fixMetaEncoding(input: String): String {
        return compactor.fixMetaEncoding(input)
    }

    private fun defaultQuotaForKind(kind: CanonicalEntryRouter.EntryKind): Int = when (kind) {
        CanonicalEntryRouter.EntryKind.LIKED_POSTS -> MAX_LIKED_POSTS_TO_STREAM
        CanonicalEntryRouter.EntryKind.SAVED_POSTS,
        CanonicalEntryRouter.EntryKind.INTERESTED_POSTS,
        CanonicalEntryRouter.EntryKind.ADS_VIEWED -> MAX_POSTS_PER_KIND
        CanonicalEntryRouter.EntryKind.PASSIVE_VIEWS -> MAX_PASSIVE_VIEWS_TO_STREAM
        CanonicalEntryRouter.EntryKind.SAVED_COLLECTIONS -> MAX_SAVED_COLLECTIONS
        else -> MAX_STRUCTURED_ITEMS_PER_KIND
    }

    private fun parseMatchedEntry(
        kind: CanonicalEntryRouter.EntryKind,
        stream: InputStream,
        maxItems: Int,
        remainingCollectionPosts: IntArray,
        rawItems: MutableList<RawInterestItem>,
        coOccurrences: MutableList<PostCoOccurrence>,
        rawLinkTitles: MutableList<String>
    ): Int {
        return when (kind) {
            CanonicalEntryRouter.EntryKind.LIKED_POSTS -> streamPostFile(
                inputStream = stream,
                hashtagCategory = CATEGORY_LIKED_HASHTAG,
                hashtagWeight = 2,
                ownerCategory = CATEGORY_LIKED_CREATOR,
                ownerWeight = 2,
                maxPosts = maxItems,
                filterNegativeFeedback = false,
                rawItems = rawItems,
                coOccurrences = coOccurrences
            )
            CanonicalEntryRouter.EntryKind.SAVED_POSTS -> streamPostFile(
                inputStream = stream,
                hashtagCategory = CATEGORY_SAVED_HASHTAG,
                hashtagWeight = 4,
                ownerCategory = CATEGORY_POST_SALVATO,
                ownerWeight = 5,
                maxPosts = maxItems,
                filterNegativeFeedback = false,
                rawItems = rawItems,
                coOccurrences = coOccurrences
            )
            CanonicalEntryRouter.EntryKind.SAVED_COLLECTIONS -> streamSavedCollections(
                inputStream = stream,
                maxCollections = maxItems,
                remainingPosts = remainingCollectionPosts,
                rawItems = rawItems,
                coOccurrences = coOccurrences
            )
            CanonicalEntryRouter.EntryKind.INTERESTED_POSTS -> streamPostFile(
                inputStream = stream,
                hashtagCategory = CATEGORY_INTERESTED_HASHTAG,
                hashtagWeight = 3,
                ownerCategory = CATEGORY_LIKED_CREATOR,
                ownerWeight = 3,
                maxPosts = maxItems,
                filterNegativeFeedback = true,
                rawItems = rawItems,
                coOccurrences = coOccurrences
            )
            CanonicalEntryRouter.EntryKind.ADS_VIEWED -> streamPostFile(
                inputStream = stream,
                hashtagCategory = CATEGORY_HASHTAG,
                hashtagWeight = 2,
                ownerCategory = CATEGORY_BRAND_VISUALIZZATO,
                ownerWeight = 2,
                maxPosts = maxItems,
                filterNegativeFeedback = false,
                rawItems = rawItems,
                coOccurrences = coOccurrences
            )
            CanonicalEntryRouter.EntryKind.PASSIVE_VIEWS -> streamPostFile(
                inputStream = stream,
                hashtagCategory = CATEGORY_HASHTAG,
                hashtagWeight = 1,
                ownerCategory = CATEGORY_BRAND_VISUALIZZATO,
                ownerWeight = 1,
                maxPosts = maxItems,
                filterNegativeFeedback = false,
                rawItems = rawItems,
                coOccurrences = coOccurrences
            )
            CanonicalEntryRouter.EntryKind.WORD_SEARCHES -> streamStructuredItems(
                inputStream = stream,
                category = CATEGORY_RICERCA,
                weight = 5,
                isExplicitMetaTopic = false,
                maxItems = maxItems,
                results = rawItems
            )
            CanonicalEntryRouter.EntryKind.PROFILE_SEARCHES -> streamStructuredItems(
                inputStream = stream,
                category = CATEGORY_PROFILO_CERCATO,
                weight = 5,
                isExplicitMetaTopic = false,
                maxItems = maxItems,
                results = rawItems
            )
            CanonicalEntryRouter.EntryKind.LINK_HISTORY -> streamLinkHistory(
                inputStream = stream,
                maxItems = maxItems,
                results = rawItems,
                rawLinkTitles = rawLinkTitles
            )
            CanonicalEntryRouter.EntryKind.FOLLOWING -> streamStructuredItems(
                inputStream = stream,
                category = CATEGORY_ACCOUNT_SEGUITO,
                weight = 1,
                isExplicitMetaTopic = false,
                maxItems = maxItems,
                results = rawItems
            )
            CanonicalEntryRouter.EntryKind.EXPLICIT_TOPICS -> streamStructuredItems(
                inputStream = stream,
                category = CATEGORY_HASHTAG,
                weight = 4,
                isExplicitMetaTopic = true,
                maxItems = maxItems,
                results = rawItems
            )
            CanonicalEntryRouter.EntryKind.ADVERTISERS -> {
                val jsonElement = JsonParser.parseReader(BufferedReader(InputStreamReader(stream, Charsets.UTF_8), IO_BUFFER_SIZE))
                parseAdvertisers(jsonElement, rawItems)
                1
            }
            CanonicalEntryRouter.EntryKind.LOCATIONS_PRIMARY -> {
                val jsonElement = JsonParser.parseReader(BufferedReader(InputStreamReader(stream, Charsets.UTF_8), IO_BUFFER_SIZE))
                parseLocations(jsonElement, rawItems, isPrimaryLocation = true)
                1
            }
            CanonicalEntryRouter.EntryKind.LOCATIONS_SECONDARY -> {
                val jsonElement = JsonParser.parseReader(BufferedReader(InputStreamReader(stream, Charsets.UTF_8), IO_BUFFER_SIZE))
                parseLocations(jsonElement, rawItems, isPrimaryLocation = false)
                1
            }
        }
    }

    private fun unwrapCause(t: Throwable): Throwable {
        var cur = t
        while (cur is JsonIOException && cur.cause != null) {
            cur = cur.cause!!
        }
        return cur
    }

    private fun fixLabelIfNeeded(raw: String?): String? {
        if (raw == null) return null
        return if (raw.any { it.code > 127 }) compactor.fixMetaEncoding(raw) else raw
    }

    private fun streamPostFile(
        inputStream: InputStream,
        hashtagCategory: String,
        hashtagWeight: Int,
        ownerCategory: String,
        ownerWeight: Int,
        maxPosts: Int,
        filterNegativeFeedback: Boolean,
        rawItems: MutableList<RawInterestItem>,
        coOccurrences: MutableList<PostCoOccurrence>
    ): Int {
        val reader = JsonReader(BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8), IO_BUFFER_SIZE))
        var count = 0

        fun handlePostObject() {
            var postTimestamp: Long? = null
            var isNegative = false
            var legacyTitle: String? = null
            val postOwners = mutableListOf<String>()
            val postHashtags = mutableListOf<String>()

            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "timestamp" -> {
                        if (reader.peek() == JsonToken.NUMBER) {
                            postTimestamp = reader.nextLong()
                        } else {
                            reader.skipValue()
                        }
                    }
                    "label_values" -> {
                        if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                            reader.beginArray()
                            while (reader.hasNext()) {
                                if (reader.peek() == JsonToken.BEGIN_OBJECT) {
                                    val neg = readLabelValueBlockStreaming(reader, postOwners, postHashtags)
                                    if (neg) isNegative = true
                                } else {
                                    reader.skipValue()
                                }
                            }
                            reader.endArray()
                        } else {
                            reader.skipValue()
                        }
                    }
                    "title" -> {
                        if (reader.peek() == JsonToken.STRING) {
                            legacyTitle = reader.nextString()
                        } else {
                            reader.skipValue()
                        }
                    }
                    "string_list_data", "string_map_data" -> {
                        val el = JsonParser.parseReader(reader)
                        if (postTimestamp == null) {
                            postTimestamp = extractFirstPositiveTimestamp(el)
                        }
                        val extracted = mutableListOf<String>()
                        extractStringsFromElement(el, extracted)
                        extracted.forEach { rawVal ->
                            // Apply fixMetaEncoding BEFORE checking isLetterOrDigit so Mojibake emojis ("\u00f0...") are not treated as text
                            val fixed = compactor.fixMetaEncoding(rawVal).trim()
                            if (fixed.startsWith("#")) {
                                postHashtags.add(fixed)
                            } else if (fixed.any { it.isLetterOrDigit() } && fixed.lowercase(Locale.ROOT) !in IGNORED_LABELS) {
                                postOwners.add(fixed)
                            }
                        }
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()

            if (filterNegativeFeedback && isNegative) return

            if (!legacyTitle.isNullOrBlank()) {
                val fixedTitle = compactor.fixMetaEncoding(legacyTitle!!).trim()
                if (fixedTitle.startsWith("#")) {
                    if (postHashtags.isEmpty()) postHashtags.add(fixedTitle)
                } else if (postOwners.isEmpty() && fixedTitle.lowercase(Locale.ROOT) !in IGNORED_LABELS) {
                    postOwners.add(fixedTitle)
                }
            }

            val distinctOwners = postOwners.distinctBy { it.trim().lowercase(Locale.ROOT) }
            val distinctHashtags = postHashtags.distinctBy { it.trim().lowercase(Locale.ROOT) }

            for (tag in distinctHashtags) {
                rawItems.add(RawInterestItem(hashtagCategory, tag, weightOverride = hashtagWeight, timestampSec = postTimestamp))
            }
            for (owner in distinctOwners) {
                rawItems.add(RawInterestItem(ownerCategory, owner, weightOverride = ownerWeight, timestampSec = postTimestamp))
            }
            if (distinctHashtags.isNotEmpty()) {
                coOccurrences.add(
                    PostCoOccurrence(
                        owners = distinctOwners,
                        hashtags = distinctHashtags,
                        timestampSec = postTimestamp
                    )
                )
            }
        }

        when (reader.peek()) {
            JsonToken.BEGIN_ARRAY -> {
                reader.beginArray()
                while (reader.hasNext() && count < maxPosts) {
                    if (reader.peek() == JsonToken.BEGIN_OBJECT) {
                        handlePostObject()
                        count++
                    } else {
                        reader.skipValue()
                    }
                }
            }
            JsonToken.BEGIN_OBJECT -> {
                reader.beginObject()
                while (reader.hasNext() && count < maxPosts) {
                    val key = reader.nextName()
                    if (key.lowercase(Locale.ROOT).contains("not_interest")) {
                        reader.skipValue()
                        continue
                    }
                    if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                        reader.beginArray()
                        while (reader.hasNext() && count < maxPosts) {
                            if (reader.peek() == JsonToken.BEGIN_OBJECT) {
                                handlePostObject()
                                count++
                            } else {
                                reader.skipValue()
                            }
                        }
                        if (count < maxPosts) reader.endArray()
                    } else {
                        reader.skipValue()
                    }
                }
            }
            else -> Unit
        }
        return count
    }

    private fun extractFirstPositiveTimestamp(element: JsonElement): Long? {
        when {
            element.isJsonArray -> {
                for (child in element.asJsonArray) {
                    val ts = extractFirstPositiveTimestamp(child)
                    if (ts != null) return ts
                }
            }
            element.isJsonObject -> {
                val obj = element.asJsonObject
                val tsEl = obj.get("timestamp")
                if (tsEl != null && tsEl.isJsonPrimitive && tsEl.asJsonPrimitive.isNumber) {
                    val v = tsEl.asLong
                    if (v > 0L) return v
                }
                for ((_, child) in obj.entrySet()) {
                    if (child.isJsonObject || child.isJsonArray) {
                        val ts = extractFirstPositiveTimestamp(child)
                        if (ts != null) return ts
                    }
                }
            }
        }
        return null
    }

    private fun isSkippedValueLabel(label: String?): Boolean {
        if (label == null) return false
        return label.equals("Didascalia", ignoreCase = true) ||
                label.equals("Caption", ignoreCase = true) ||
                label.equals("URL", ignoreCase = true) ||
                label.startsWith("URL ", ignoreCase = true) ||
                label.equals("Titolo", ignoreCase = true) ||
                label.equals("Title", ignoreCase = true)
    }

    private fun readLabelValueBlockStreaming(
        reader: JsonReader,
        outOwners: MutableList<String>,
        outHashtags: MutableList<String>
    ): Boolean {
        var label: String? = null
        var title: String? = null
        var value: String? = null
        var isNegativeFeedback = false
        val pendingNames = mutableListOf<String>()
        val pendingUsernames = mutableListOf<String>()

        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "label" -> {
                    label = if (reader.peek() == JsonToken.STRING) fixLabelIfNeeded(reader.nextString()) else { reader.skipValue(); null }
                }
                "title" -> {
                    title = if (reader.peek() == JsonToken.STRING) fixLabelIfNeeded(reader.nextString()) else { reader.skipValue(); null }
                }
                "value" -> {
                    if (isSkippedValueLabel(label)) {
                        reader.skipValue()
                    } else if (reader.peek() == JsonToken.STRING) {
                        value = reader.nextString()
                    } else {
                        reader.skipValue()
                    }
                }
                "dict" -> {
                    if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                        readDictArrayStreaming(reader, outOwners, outHashtags, pendingNames, pendingUsernames)
                    } else {
                        reader.skipValue()
                    }
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()

        if (label != null && label.equals("Feedback", ignoreCase = true) && value != null) {
            val vLower = compactor.fixMetaEncoding(value!!).lowercase(Locale.ROOT)
            if (NEGATIVE_FEEDBACK_KEYWORDS.any { vLower.contains(it) }) {
                isNegativeFeedback = true
            }
        }

        val blockName = title ?: label ?: ""
        when {
            blockName.equals("Hashtag", ignoreCase = true) || blockName.equals("Hashtags", ignoreCase = true) -> {
                outHashtags.addAll(pendingNames)
            }
            blockName.equals("Titolare", ignoreCase = true) ||
                    blockName.equals("Autore", ignoreCase = true) ||
                    blockName.equals("Author", ignoreCase = true) ||
                    blockName.equals("Owner", ignoreCase = true) ||
                    blockName.equals("Advertiser", ignoreCase = true) -> {
                outOwners.addAll(pendingNames)
                outOwners.addAll(pendingUsernames)
                if (!value.isNullOrBlank()) outOwners.add(value!!)
            }
        }

        return isNegativeFeedback
    }

    private fun readDictArrayStreaming(
        reader: JsonReader,
        outOwners: MutableList<String>,
        outHashtags: MutableList<String>,
        outLocalNames: MutableList<String>,
        outLocalUsernames: MutableList<String>
    ) {
        reader.beginArray()
        while (reader.hasNext()) {
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                reader.skipValue()
                continue
            }
            var innerLabel: String? = null
            var innerTitle: String? = null
            var innerValue: String? = null
            val childNames = mutableListOf<String>()
            val childUsernames = mutableListOf<String>()

            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "label" -> {
                        innerLabel = if (reader.peek() == JsonToken.STRING) fixLabelIfNeeded(reader.nextString()) else { reader.skipValue(); null }
                    }
                    "title" -> {
                        innerTitle = if (reader.peek() == JsonToken.STRING) fixLabelIfNeeded(reader.nextString()) else { reader.skipValue(); null }
                    }
                    "value" -> {
                        if (isSkippedValueLabel(innerLabel)) {
                            reader.skipValue()
                        } else if (reader.peek() == JsonToken.STRING) {
                            innerValue = reader.nextString()
                        } else {
                            reader.skipValue()
                        }
                    }
                    "dict" -> {
                        if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                            readDictArrayStreaming(reader, outOwners, outHashtags, childNames, childUsernames)
                        } else {
                            reader.skipValue()
                        }
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()

            val t = innerTitle ?: ""
            when {
                t.equals("Hashtag", ignoreCase = true) || t.equals("Hashtags", ignoreCase = true) -> {
                    outHashtags.addAll(childNames)
                }
                t.equals("Titolare", ignoreCase = true) ||
                        t.equals("Autore", ignoreCase = true) ||
                        t.equals("Author", ignoreCase = true) ||
                        t.equals("Owner", ignoreCase = true) ||
                        t.equals("Advertiser", ignoreCase = true) -> {
                    outOwners.addAll(childNames)
                    outOwners.addAll(childUsernames)
                    if (!innerValue.isNullOrBlank()) outOwners.add(innerValue!!)
                }
                t.equals("Brand partner", ignoreCase = true) -> Unit
                else -> {
                    outLocalNames.addAll(childNames)
                    outLocalUsernames.addAll(childUsernames)
                    if (innerLabel != null && !innerValue.isNullOrBlank()) {
                        when {
                            innerLabel.equals("Nome", ignoreCase = true) || innerLabel.equals("Name", ignoreCase = true) -> {
                                outLocalNames.add(innerValue!!)
                            }
                            innerLabel.equals("Nome utente", ignoreCase = true) || innerLabel.equals("Username", ignoreCase = true) -> {
                                outLocalUsernames.add(innerValue!!)
                            }
                        }
                    }
                }
            }
        }
        reader.endArray()
    }

    private fun streamSavedCollections(
        inputStream: InputStream,
        maxCollections: Int,
        remainingPosts: IntArray,
        rawItems: MutableList<RawInterestItem>,
        coOccurrences: MutableList<PostCoOccurrence>
    ): Int {
        var collectionsProcessed = 0
        streamTopLevelJsonItems(inputStream, maxItems = maxCollections, skipNotInterestedKeys = false) { item ->
            collectionsProcessed++
            if (!item.isJsonObject) return@streamTopLevelJsonItems
            val obj = item.asJsonObject
            val labelValues = obj.get("label_values")?.takeIf { it.isJsonArray }?.asJsonArray ?: return@streamTopLevelJsonItems

            var collectionName: String? = null
            var postsInCollection = 0

            for (lv in labelValues) {
                if (!lv.isJsonObject) continue
                val lvObj = lv.asJsonObject
                val label = fixLabelIfNeeded(lvObj.getStringOrNull("label"))
                if (label != null && (label.equals("Nome", ignoreCase = true) || label.equals("Name", ignoreCase = true))) {
                    collectionName = lvObj.getStringOrNull("value")
                } else if (lvObj.has("dict") && lvObj.get("dict").isJsonArray) {
                    val postsDict = lvObj.getAsJsonArray("dict")
                    postsInCollection += postsDict.size()
                    for (postEntry in postsDict) {
                        if (remainingPosts[0] <= 0) break
                        remainingPosts[0]--
                        val postOwners = mutableListOf<String>()
                        val postHashtags = mutableListOf<String>()
                        extractHashtagsAndOwnersRecursive(postEntry, postOwners, postHashtags)
                        val distinctOwners = postOwners.distinctBy { it.trim().lowercase(Locale.ROOT) }
                        val distinctHashtags = postHashtags.distinctBy { it.trim().lowercase(Locale.ROOT) }
                        for (tag in distinctHashtags) {
                            rawItems.add(RawInterestItem(CATEGORY_SAVED_HASHTAG, tag, weightOverride = 2))
                        }
                        for (owner in distinctOwners) {
                            rawItems.add(RawInterestItem(CATEGORY_POST_SALVATO, owner, weightOverride = 3))
                        }
                        if (distinctOwners.isNotEmpty() && distinctHashtags.isNotEmpty()) {
                            coOccurrences.add(PostCoOccurrence(owners = distinctOwners, hashtags = distinctHashtags))
                        }
                    }
                }
            }

            if (!collectionName.isNullOrBlank()) {
                val fixedName = compactor.fixMetaEncoding(collectionName)
                val collectionWeight = 10 + minOf(15, postsInCollection / 5)
                val segments = fixedName.split(',', '/', '&', '+', ';')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                for (seg in segments) {
                    rawItems.add(
                        RawInterestItem(
                            category = CATEGORY_SAVED_COLLECTION,
                            rawTopic = seg,
                            weightOverride = collectionWeight,
                            isExplicitMetaTopic = true
                        )
                    )
                }
            }
        }
        return collectionsProcessed
    }

    private fun streamStructuredItems(
        inputStream: InputStream,
        category: String,
        weight: Int,
        isExplicitMetaTopic: Boolean,
        maxItems: Int,
        results: MutableList<RawInterestItem>
    ): Int {
        var count = 0
        streamTopLevelJsonItems(inputStream, maxItems = maxItems, skipNotInterestedKeys = false) { itemEl ->
            count++
            if (itemEl.isJsonPrimitive && itemEl.asJsonPrimitive.isString) {
                results.add(RawInterestItem(category, itemEl.asString, weight, isExplicitMetaTopic))
            } else {
                val perItemValues = mutableListOf<String>()
                extractStringsFromElement(itemEl, perItemValues)
                val distinctWithinItem = perItemValues.distinctBy { it.trim().lowercase(Locale.ROOT) }
                for (rawVal in distinctWithinItem) {
                    results.add(RawInterestItem(category, rawVal, weight, isExplicitMetaTopic))
                }
            }
        }
        return count
    }

    private fun streamLinkHistory(
        inputStream: InputStream,
        maxItems: Int,
        results: MutableList<RawInterestItem>,
        rawLinkTitles: MutableList<String>
    ): Int {
        var count = 0
        streamTopLevelJsonItems(inputStream, maxItems = maxItems, skipNotInterestedKeys = false) { item ->
            count++
            if (!item.isJsonObject) return@streamTopLevelJsonItems
            val itemObj = item.asJsonObject
            var foundTitle = false

            if (itemObj.has("label_values") && itemObj.get("label_values").isJsonArray) {
                for (entry in itemObj.getAsJsonArray("label_values")) {
                    if (!entry.isJsonObject) continue
                    val obj = entry.asJsonObject
                    val label = fixLabelIfNeeded(obj.getStringOrNull("label")) ?: ""
                    if (label.contains("Titolo della pagina", ignoreCase = true) ||
                        label.contains("Page title", ignoreCase = true) ||
                        label.equals("Title", ignoreCase = true) ||
                        label.equals("Titolo", ignoreCase = true)
                    ) {
                        val rawValue = obj.getStringOrNull("value")
                        if (!rawValue.isNullOrBlank()) {
                            rawLinkTitles.add(rawValue)
                            results.add(RawInterestItem(CATEGORY_LINK_VISITATO, rawValue, weightOverride = 5))
                            foundTitle = true
                        }
                    }
                }
            }

            if (!foundTitle) {
                val fallbackValues = mutableListOf<String>()
                extractStringsFromElement(itemObj, fallbackValues)
                fallbackValues
                    .filter { !it.startsWith("http", ignoreCase = true) && !it.startsWith("www.", ignoreCase = true) }
                    .distinctBy { it.lowercase(Locale.ROOT) }
                    .forEach { rawValue ->
                        rawLinkTitles.add(rawValue)
                        results.add(RawInterestItem(CATEGORY_LINK_VISITATO, rawValue, weightOverride = 5))
                    }
            }
        }
        return count
    }

    private fun streamTopLevelJsonItems(
        inputStream: InputStream,
        maxItems: Int,
        skipNotInterestedKeys: Boolean,
        onItem: (JsonElement) -> Unit
    ) {
        val reader = JsonReader(BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8), IO_BUFFER_SIZE))
        var count = 0

        when (reader.peek()) {
            JsonToken.BEGIN_ARRAY -> {
                reader.beginArray()
                while (reader.hasNext() && count < maxItems) {
                    val el = JsonParser.parseReader(reader)
                    onItem(el)
                    count++
                }
            }
            JsonToken.BEGIN_OBJECT -> {
                reader.beginObject()
                var foundArray = false
                while (reader.hasNext() && count < maxItems) {
                    val key = reader.nextName()
                    if (skipNotInterestedKeys && key.lowercase(Locale.ROOT).contains("not_interest")) {
                        reader.skipValue()
                        continue
                    }
                    if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                        foundArray = true
                        reader.beginArray()
                        while (reader.hasNext() && count < maxItems) {
                            val el = JsonParser.parseReader(reader)
                            onItem(el)
                            count++
                        }
                        if (count < maxItems) {
                            reader.endArray()
                        }
                    } else {
                        reader.skipValue()
                    }
                }
                if (!foundArray && count == 0) {
                    // Nothing to emit if object had no arrays
                }
            }
            else -> Unit
        }
    }

    private fun extractHashtagsAndOwnersRecursive(
        element: JsonElement,
        outOwners: MutableList<String>,
        outHashtags: MutableList<String>
    ) {
        when {
            element.isJsonArray -> {
                for (child in element.asJsonArray) {
                    extractHashtagsAndOwnersRecursive(child, outOwners, outHashtags)
                }
            }
            element.isJsonObject -> {
                val obj = element.asJsonObject
                val title = fixLabelIfNeeded(obj.getStringOrNull("title") ?: obj.getStringOrNull("label")) ?: ""

                when {
                    title.equals("Hashtag", ignoreCase = true) || title.equals("Hashtags", ignoreCase = true) -> {
                        outHashtags.addAll(extractNamesFromDict(obj, includeUsername = false))
                        return
                    }
                    title.equals("Titolare", ignoreCase = true) ||
                            title.equals("Autore", ignoreCase = true) ||
                            title.equals("Author", ignoreCase = true) ||
                            title.equals("Owner", ignoreCase = true) ||
                            title.equals("Advertiser", ignoreCase = true) -> {
                        outOwners.addAll(extractNamesFromDict(obj, includeUsername = true))
                        val directVal = obj.getStringOrNull("value")
                        if (!directVal.isNullOrBlank()) {
                            outOwners.add(directVal)
                        }
                        return
                    }
                }

                for ((_, child) in obj.entrySet()) {
                    if (child.isJsonObject || child.isJsonArray) {
                        extractHashtagsAndOwnersRecursive(child, outOwners, outHashtags)
                    }
                }
            }
        }
    }

    private fun parseStructuredItems(
        root: JsonElement,
        category: String,
        weight: Int,
        isExplicitMetaTopic: Boolean,
        results: MutableList<RawInterestItem>
    ) {
        val itemElements = collectTopLevelArrayItems(root)
        for (itemEl in itemElements) {
            if (itemEl.isJsonPrimitive && itemEl.asJsonPrimitive.isString) {
                results.add(RawInterestItem(category, itemEl.asString, weight, isExplicitMetaTopic))
            } else {
                val perItemValues = mutableListOf<String>()
                extractStringsFromElement(itemEl, perItemValues)
                val distinctWithinItem = perItemValues.distinctBy { it.trim().lowercase(Locale.ROOT) }
                for (rawVal in distinctWithinItem) {
                    results.add(RawInterestItem(category, rawVal, weight, isExplicitMetaTopic))
                }
            }
        }
    }

    private fun parseAdvertisers(root: JsonElement, results: MutableList<RawInterestItem>) {
        val candidates = mutableListOf<String>()

        fun extractRecursive(el: JsonElement) {
            when {
                el.isJsonObject -> {
                    val obj = el.asJsonObject
                    if (obj.has("vec") && obj.get("vec").isJsonArray) {
                        for (vecItem in obj.getAsJsonArray("vec")) {
                            if (vecItem.isJsonObject) {
                                vecItem.asJsonObject.getStringOrNull("value")?.let { candidates.add(it) }
                            } else if (vecItem.isJsonPrimitive && vecItem.asJsonPrimitive.isString) {
                                candidates.add(vecItem.asString)
                            }
                        }
                    }
                    obj.getStringOrNull("advertiser_name")?.let { candidates.add(it) }

                    if (!obj.has("vec") && !obj.has("advertiser_name") && !obj.has("label_values") && !obj.has("ig_custom_audiences_all_types")) {
                        obj.getStringOrNull("value")?.let { candidates.add(it) }
                        obj.getStringOrNull("title")?.let { candidates.add(it) }
                        obj.getStringOrNull("name")?.let { candidates.add(it) }
                    }

                    for ((_, child) in obj.entrySet()) {
                        if (child.isJsonObject || child.isJsonArray) {
                            extractRecursive(child)
                        }
                    }
                }
                el.isJsonArray -> {
                    for (child in el.asJsonArray) {
                        if (child.isJsonPrimitive && child.asJsonPrimitive.isString) {
                            candidates.add(child.asString)
                        } else {
                            extractRecursive(child)
                        }
                    }
                }
            }
        }

        extractRecursive(root)

        for (raw in candidates) {
            results.add(RawInterestItem(CATEGORY_BRAND_AFFINE, raw, weightOverride = 1))
        }
    }

    private fun parseLocations(
        root: JsonElement,
        results: MutableList<RawInterestItem>,
        isPrimaryLocation: Boolean
    ) {
        val primaryWeight = if (isPrimaryLocation) 5 else 2
        val targetCategory = if (isPrimaryLocation) CATEGORY_LOCATION else CATEGORY_SECONDARY_LOCATION
        var foundMeta2026 = false

        fun walkLocations(el: JsonElement) {
            when {
                el.isJsonArray -> el.asJsonArray.forEach { walkLocations(it) }
                el.isJsonObject -> {
                    val obj = el.asJsonObject
                    val label = compactor.fixMetaEncoding(obj.getStringOrNull("label") ?: "").lowercase(Locale.ROOT)
                    if (label.contains("spiegazione") || label.contains("explanation")) return

                    if (label == "città" || label == "citta" || label == "city") {
                        obj.getStringOrNull("value")?.let {
                            results.add(RawInterestItem(targetCategory, it, weightOverride = primaryWeight))
                            foundMeta2026 = true
                        }
                        return
                    }
                    if (label == "area" || label == "region" || label == "regione") {
                        obj.getStringOrNull("value")?.let {
                            results.add(RawInterestItem(CATEGORY_SECONDARY_LOCATION, it, weightOverride = 1))
                            foundMeta2026 = true
                        }
                        return
                    }

                    if (obj.has("vec") && obj.get("vec").isJsonArray) {
                        for (vecItem in obj.getAsJsonArray("vec")) {
                            if (vecItem.isJsonObject) {
                                vecItem.asJsonObject.getStringOrNull("value")?.let {
                                    results.add(RawInterestItem(targetCategory, it, weightOverride = primaryWeight))
                                    foundMeta2026 = true
                                }
                            } else if (vecItem.isJsonPrimitive && vecItem.asJsonPrimitive.isString) {
                                results.add(RawInterestItem(targetCategory, vecItem.asString, weightOverride = primaryWeight))
                                foundMeta2026 = true
                            }
                        }
                    }

                    for ((_, child) in obj.entrySet()) {
                        if (child.isJsonObject || child.isJsonArray) {
                            walkLocations(child)
                        }
                    }
                }
            }
        }

        walkLocations(root)

        if (!foundMeta2026) {
            parseStructuredItems(root, targetCategory, primaryWeight, isExplicitMetaTopic = false, results)
        }
    }

    private fun collectTopLevelArrayItems(
        root: JsonElement,
        skipNotInterestedKeys: Boolean = false
    ): List<JsonElement> {
        val items = mutableListOf<JsonElement>()
        when {
            root.isJsonArray -> root.asJsonArray.forEach { items.add(it) }
            root.isJsonObject -> {
                val obj = root.asJsonObject
                var foundArray = false
                for ((key, value) in obj.entrySet()) {
                    if (skipNotInterestedKeys && key.lowercase(Locale.ROOT).contains("not_interest")) {
                        continue
                    }
                    if (value.isJsonArray) {
                        foundArray = true
                        value.asJsonArray.forEach { items.add(it) }
                    }
                }
                if (!foundArray) {
                    items.add(obj)
                }
            }
        }
        return items
    }

    private fun extractStringsFromElement(element: JsonElement, collector: MutableList<String>) {
        when {
            element.isJsonPrimitive -> {
                if (element.asJsonPrimitive.isString) {
                    collector.add(element.asString)
                }
            }
            element.isJsonArray -> {
                for (child in element.asJsonArray) {
                    extractStringsFromElement(child, collector)
                }
            }
            element.isJsonObject -> {
                val obj = element.asJsonObject

                if (obj.has("label_values") && obj.get("label_values").isJsonArray) {
                    for (lv in obj.getAsJsonArray("label_values")) {
                        if (!lv.isJsonObject) continue
                        val lvObj = lv.asJsonObject
                        val label = fixLabelIfNeeded(lvObj.getStringOrNull("label"))?.lowercase(Locale.ROOT) ?: ""
                        if (label in IGNORED_LABELS) continue
                        lvObj.getStringOrNull("value")?.let { collector.add(it) }
                        if (lvObj.has("dict")) {
                            collector.addAll(extractNamesFromDict(lvObj, includeUsername = false))
                        }
                        if (lvObj.has("vec")) {
                            extractStringsFromElement(lvObj.get("vec"), collector)
                        }
                    }
                }

                val isContainer = obj.has("string_map_data") || obj.has("label_values") || obj.has("string_list_data")
                val titleVal = obj.getStringOrNull("title")
                if (!titleVal.isNullOrBlank()) {
                    collector.add(titleVal)
                }

                if (!isContainer) {
                    val label = fixLabelIfNeeded(obj.getStringOrNull("label"))?.lowercase(Locale.ROOT) ?: ""
                    if (label !in IGNORED_LABELS) {
                        obj.getStringOrNull("value")?.let { collector.add(it) }
                        obj.getStringOrNull("name")?.let { collector.add(it) }
                    }
                }

                for ((key, child) in obj.entrySet()) {
                    val lowerKey = key.lowercase(Locale.ROOT)
                    if (lowerKey in IGNORED_LABELS || lowerKey == "label_values") continue
                    if (child.isJsonObject || child.isJsonArray) {
                        extractStringsFromElement(child, collector)
                    }
                }
            }
        }
    }

    private fun extractNamesFromDict(element: JsonElement, includeUsername: Boolean): List<String> {
        val names = mutableListOf<String>()
        fun find(el: JsonElement) {
            when {
                el.isJsonObject -> {
                    val obj = el.asJsonObject
                    val label = fixLabelIfNeeded(obj.getStringOrNull("label"))
                    val value = obj.getStringOrNull("value")
                    val isNameLabel = label != null && (
                        label.equals("Nome", ignoreCase = true) ||
                                label.equals("Name", ignoreCase = true) ||
                                (includeUsername && (label.equals("Nome utente", ignoreCase = true) || label.equals("Username", ignoreCase = true)))
                    )
                    if (isNameLabel && !value.isNullOrBlank()) {
                        names.add(value)
                    }
                    for ((_, child) in obj.entrySet()) {
                        find(child)
                    }
                }
                el.isJsonArray -> {
                    for (child in el.asJsonArray) {
                        find(child)
                    }
                }
            }
        }
        find(element)
        return names
    }

    private fun JsonObject.getStringOrNull(memberName: String): String? {
        val el = this.get(memberName) ?: return null
        return if (el.isJsonPrimitive && el.asJsonPrimitive.isString) el.asString else null
    }
}

package com.example.digitalwellbeign.data.parser

import android.content.ContentResolver
import android.net.Uri
import com.example.digitalwellbeign.data.local.UserInterestEntity
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * Parser per archivi GDPR (file .zip esportati da Instagram / Meta).
 * Esegue lo streaming delle entry del file ZIP tramite [ZipInputStream] senza decomprimere
 * l'archivio su disco, estrae sia gli elementi strutturati sia le co-occorrenze per post
 * (`Titolare <-> Hashtag`) e i titoli grezzi di `link_history.json`, delegando a [InterestCompactor]
 * l'estrazione dei Macro-Interessi agnostici al dominio.
 */
class GdprZipParser(
    private val contentResolver: ContentResolver,
    private val compactor: InterestCompactor = InterestCompactor()
) {

    companion object {
        const val CATEGORY_MACRO_INTEREST = InterestCompactor.CATEGORY_MACRO_INTEREST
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

        private val RELEVANT_TOPIC_KEYWORDS = listOf(
            "your_topics",
            "ads_interests",
            "recommended_topics",
            "interests"
        )

        private val IGNORED_LABELS = setOf(
            "ora", "data", "time", "date", "timestamp", "url", "uri", "href", "link", "azione", "action"
        )
    }

    /**
     * Esegue il parsing in streaming dell'archivio ZIP indicato dall'[uri],
     * estraendo e compattando i Macro-Interessi dell'utente su [Dispatchers.IO].
     */
    suspend fun parseInterestsFromZip(uri: Uri): List<UserInterestEntity> = withContext(Dispatchers.IO) {
        val inputStream = try {
            contentResolver.openInputStream(uri)
        } catch (_: Exception) {
            return@withContext emptyList()
        } ?: return@withContext emptyList()

        parseInterestsFromStream(inputStream)
    }

    /**
     * Esegue il parsing in streaming da un [InputStream] ZIP aperto, estraendo tutti i segnali
     * e le co-occorrenze per post per produrre i Top-20 Macro-Interessi + Top-5 Luoghi di Interesse.
     */
    fun parseInterestsFromStream(inputStream: InputStream): List<UserInterestEntity> {
        val rawItems = mutableListOf<RawInterestItem>()
        val coOccurrences = mutableListOf<PostCoOccurrence>()
        val rawLinkTitles = mutableListOf<String>()
        val baseTimestamp = System.currentTimeMillis()

        try {
            ZipInputStream(BufferedInputStream(inputStream)).use { zipStream ->
                var entry: ZipEntry? = zipStream.nextEntry

                while (entry != null) {
                    if (isRelevantEntry(entry)) {
                        val entryName = entry.name.lowercase(Locale.ROOT)
                        val fileName = entryName.substringAfterLast('/').substringAfterLast('\\')
                        try {
                            val jsonContent = readEntryContent(zipStream)
                            val jsonElement = JsonParser.parseString(jsonContent)

                            when {
                                fileName == "word_or_phrase_searches.json" -> {
                                    parseStructuredItems(jsonElement, CATEGORY_RICERCA, weight = 5, isExplicitMetaTopic = false, rawItems)
                                }
                                fileName == "profile_searches.json" -> {
                                    parseStructuredItems(jsonElement, CATEGORY_PROFILO_CERCATO, weight = 5, isExplicitMetaTopic = false, rawItems)
                                }
                                fileName == "saved_posts.json" -> {
                                    parseStructuredItems(jsonElement, CATEGORY_POST_SALVATO, weight = 5, isExplicitMetaTopic = false, rawItems)
                                }
                                fileName == "link_history.json" -> {
                                    parseLinkHistory(jsonElement, rawItems, rawLinkTitles)
                                }
                                fileName == "ads_viewed.json" ||
                                        fileName.contains("posts_you're_interested") ||
                                        fileName.contains("posts_you_re_interested") -> {
                                    parseAdsAndPostsViewed(jsonElement, rawItems, coOccurrences)
                                }
                                fileName.contains("advertisers_using_your_activity") -> {
                                    parseAdvertisers(jsonElement, rawItems)
                                }
                                fileName == "following.json" -> {
                                    parseStructuredItems(jsonElement, CATEGORY_ACCOUNT_SEGUITO, weight = 1, isExplicitMetaTopic = false, rawItems)
                                }
                                fileName == "locations_of_interest.json" ||
                                        fileName == "profile_based_in.json" -> {
                                    val isPrimaryLocation = fileName == "profile_based_in.json"
                                    parseLocations(jsonElement, rawItems, isPrimaryLocation)
                                }
                                else -> {
                                    // your_topics.json, ads_interests.json, recommended_topics.json
                                    parseStructuredItems(jsonElement, CATEGORY_HASHTAG, weight = 4, isExplicitMetaTopic = true, rawItems)
                                }
                            }
                        } catch (_: Exception) {
                            // Ignora file JSON malformati e prosegue con le altre entry dello stream
                        }
                    }
                    zipStream.closeEntry()
                    entry = zipStream.nextEntry
                }
            }
        } catch (_: Exception) {
            // Gestione sicura di stream ZIP corrotti o troncati
        }

        return compactor.compactAndRank(
            rawItems = rawItems,
            baseTimestamp = baseTimestamp,
            coOccurrences = coOccurrences,
            rawLinkTitles = rawLinkTitles
        )
    }

    /**
     * Normalizza un singolo topic applicando la Blacklist Universale, la pulizia di brand/link
     * e lo stripping di suffissi social e cifre finali.
     */
    fun normalizeTopic(rawTopic: String, category: String = CATEGORY_HASHTAG): String? {
        return compactor.normalizeSingleTopic(rawTopic, category)
    }

    /**
     * Corregge il problema di Mojibake presente negli export dati di Meta/Instagram.
     */
    fun fixMetaEncoding(input: String): String {
        return compactor.fixMetaEncoding(input)
    }

    private fun isRelevantEntry(entry: ZipEntry): Boolean {
        if (entry.isDirectory) return false
        val name = entry.name.lowercase(Locale.ROOT)
        if (!name.endsWith(".json")) return false
        val fileName = name.substringAfterLast('/').substringAfterLast('\\')

        if (fileName.contains("other_categories_used_to_reach_you")) return false
        if (fileName.contains("hide_stor") || fileName.contains("hidden_stor")) return false
        if (fileName.contains("removed_sug") || fileName.contains("dismissed_sug") || fileName.contains("suggest")) return false
        if (fileName.contains("favorit")) return false
        if (fileName.contains("follower") || fileName.contains("follow_request") || fileName.contains("pending_follow") || fileName.contains("recent_follow")) {
            return false
        }
        if (fileName.contains("not_interest") && !fileName.contains("interested_or_not_interested")) {
            return false
        }

        return fileName == "word_or_phrase_searches.json" ||
                fileName == "profile_searches.json" ||
                fileName == "link_history.json" ||
                fileName == "ads_viewed.json" ||
                fileName.contains("posts_you're_interested") ||
                fileName.contains("posts_you_re_interested") ||
                fileName.contains("advertisers_using_your_activity") ||
                fileName == "saved_posts.json" ||
                fileName == "following.json" ||
                fileName == "locations_of_interest.json" ||
                fileName == "profile_based_in.json" ||
                RELEVANT_TOPIC_KEYWORDS.any { fileName.contains(it) }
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

    /**
     * Parsing di `link_history.json`: salva sia il titolo completo per il Cross-Entity Token Voting
     * sia l'elemento `Link Visitato` (+5) per il calcolo dell'affinità brand/sito.
     */
    private fun parseLinkHistory(
        root: JsonElement,
        results: MutableList<RawInterestItem>,
        rawLinkTitles: MutableList<String>
    ) {
        val itemElements = collectTopLevelArrayItems(root)
        for (item in itemElements) {
            if (!item.isJsonObject) continue
            val itemObj = item.asJsonObject
            var foundTitle = false

            if (itemObj.has("label_values") && itemObj.get("label_values").isJsonArray) {
                for (entry in itemObj.getAsJsonArray("label_values")) {
                    if (!entry.isJsonObject) continue
                    val obj = entry.asJsonObject
                    val label = obj.getStringOrNull("label") ?: ""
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
    }

    /**
     * Parsing di `ads_viewed.json` e `posts_you're_interested_or_not_interested_in.json`:
     * estrae gli `Hashtag` (`Interesse (Hashtag)`), i `Titolari` (`Brand Visualizzato`)
     * e registra la coppia di co-occorrenza `PostCoOccurrence(owners, hashtags)` per ogni singolo post.
     */
    private fun parseAdsAndPostsViewed(
        root: JsonElement,
        results: MutableList<RawInterestItem>,
        coOccurrences: MutableList<PostCoOccurrence>
    ) {
        val itemElements = collectTopLevelArrayItems(root, skipNotInterestedKeys = true)

        for (item in itemElements) {
            if (!item.isJsonObject) continue
            val itemObj = item.asJsonObject
            var handledByLabelValues = false
            val postOwners = mutableListOf<String>()
            val postHashtags = mutableListOf<String>()

            if (itemObj.has("label_values") && itemObj.get("label_values").isJsonArray) {
                val labelValues = itemObj.getAsJsonArray("label_values")
                for (block in labelValues) {
                    if (!block.isJsonObject) continue
                    val blockObj = block.asJsonObject
                    val title = blockObj.getStringOrNull("title") ?: blockObj.getStringOrNull("label") ?: ""

                    when {
                        title.contains("Hashtag", ignoreCase = true) -> {
                            val names = extractNamesFromDict(blockObj)
                            for (rawName in names) {
                                postHashtags.add(rawName)
                                results.add(RawInterestItem(CATEGORY_HASHTAG, rawName, weightOverride = 2))
                                handledByLabelValues = true
                            }
                        }
                        title.equals("Titolare", ignoreCase = true) ||
                                title.equals("Autore", ignoreCase = true) ||
                                title.equals("Author", ignoreCase = true) ||
                                title.equals("Owner", ignoreCase = true) ||
                                title.equals("Advertiser", ignoreCase = true) -> {
                            val names = extractNamesFromDict(blockObj)
                            for (rawName in names) {
                                postOwners.add(rawName)
                                results.add(RawInterestItem(CATEGORY_BRAND_VISUALIZZATO, rawName, weightOverride = 2))
                                handledByLabelValues = true
                            }
                            val directVal = blockObj.getStringOrNull("value")
                            if (!directVal.isNullOrBlank()) {
                                postOwners.add(directVal)
                                results.add(RawInterestItem(CATEGORY_BRAND_VISUALIZZATO, directVal, weightOverride = 2))
                                handledByLabelValues = true
                            }
                        }
                    }
                }
            }

            if (postOwners.isNotEmpty() && postHashtags.isNotEmpty()) {
                coOccurrences.add(PostCoOccurrence(owners = postOwners, hashtags = postHashtags))
            }

            if (!handledByLabelValues) {
                val fallback = mutableListOf<String>()
                extractStringsFromElement(itemObj, fallback)
                fallback.distinctBy { it.lowercase(Locale.ROOT) }.forEach { rawVal ->
                    val targetCat = if (rawVal.trim().startsWith("#")) CATEGORY_HASHTAG else CATEGORY_BRAND_VISUALIZZATO
                    results.add(RawInterestItem(targetCat, rawVal, weightOverride = 2))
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
        val weight = if (isPrimaryLocation) 5 else 2
        parseStructuredItems(root, CATEGORY_LOCATION, weight, isExplicitMetaTopic = false, results)
    }

    private fun collectTopLevelArrayItems(
        root: JsonElement,
        skipNotInterestedKeys: Boolean = false
    ): List<JsonElement> {
        val items = mutableListOf<JsonElement>()
        when {
            root.isJsonArray -> {
                root.asJsonArray.forEach { items.add(it) }
            }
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
                        val label = lvObj.getStringOrNull("label")?.lowercase(Locale.ROOT) ?: ""
                        if (label in IGNORED_LABELS) continue
                        lvObj.getStringOrNull("value")?.let { collector.add(it) }
                        if (lvObj.has("dict")) {
                            collector.addAll(extractNamesFromDict(lvObj))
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
                    val label = obj.getStringOrNull("label")?.lowercase(Locale.ROOT) ?: ""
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

    private fun extractNamesFromDict(element: JsonElement): List<String> {
        val names = mutableListOf<String>()
        fun find(el: JsonElement) {
            when {
                el.isJsonObject -> {
                    val obj = el.asJsonObject
                    val label = obj.getStringOrNull("label")
                    val value = obj.getStringOrNull("value")
                    if (label != null &&
                        (label.equals("Nome", ignoreCase = true) || label.equals("Name", ignoreCase = true)) &&
                        !value.isNullOrBlank()
                    ) {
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

    private fun readEntryContent(zipStream: ZipInputStream): String {
        val outputStream = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var bytesRead: Int
        while (zipStream.read(buffer).also { bytesRead = it } != -1) {
            outputStream.write(buffer, 0, bytesRead)
        }
        return outputStream.toString(Charsets.UTF_8.name())
    }
}

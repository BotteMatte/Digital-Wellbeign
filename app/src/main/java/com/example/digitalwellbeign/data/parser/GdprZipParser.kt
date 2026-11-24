package com.example.digitalwellbeign.data.parser

import android.content.ContentResolver
import android.net.Uri
import com.example.digitalwellbeign.data.local.UserInterestEntity
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * Parser per archivi GDPR (file .zip esportati da Instagram / Meta).
 * Esegue lo streaming delle entry del file ZIP tramite [ZipInputStream] e [JsonReader]
 * a memoria costante (anti-OOM anche su `liked_posts.json` da 50+ MB), supporta sia il formato
 * Meta 2026 (`label_values` / `Contenuti multimediali` / `saved_collections` / `saved_posts` / `liked_posts`)
 * sia i formati legacy (`string_map_data` / `string_list_data` / `your_topics`), e delega a [InterestCompactor]
 * l'estrazione dei Macro-Interessi agnostici al dominio.
 */
class GdprZipParser(
    private val contentResolver: ContentResolver,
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

        private const val MAX_LIKED_POSTS_TO_STREAM = 1_500
        private const val MAX_POSTS_PER_FILE = 5_000
        private const val MAX_PASSIVE_VIEWS_TO_STREAM = 1_000
        private const val ZIP_BUFFER_SIZE = 65_536

        private val RELEVANT_TOPIC_KEYWORDS = listOf(
            "your_topics",
            "ads_interests",
            "recommended_topics"
        )

        private val IGNORED_LABELS = setOf(
            "ora", "data", "time", "date", "timestamp", "url", "uri", "href", "link",
            "azione", "action", "didascalia", "caption", "spiegazione sull'uso", "explanation",
            "tipo", "privacy", "feedback", "superficie", "origine"
        )

        private val NEGATIVE_FEEDBACK_KEYWORDS = listOf(
            "vedi meno", "non mi interessa", "see less", "not interested", "nascondi", "hide"
        )
    }

    /**
     * Wrapper per evitare che `JsonReader` / `InputStreamReader` chiudano lo [ZipInputStream] principale
     * al termine della singola entry.
     */
    private class NonClosingInputStream(input: InputStream) : FilterInputStream(input) {
        override fun close() {
            // Intenzionalmente vuoto: la chiusura è gestita da ZipInputStream.closeEntry()
        }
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
     * attivi (collezioni salvate, post salvati, post piaciuti, post "Vedi altro", ricerche, link, following)
     * e le co-occorrenze per post per produrre i Top-20 Macro-Interessi + Top-5 Luoghi di Interesse.
     */
    fun parseInterestsFromStream(inputStream: InputStream): List<UserInterestEntity> {
        val rawItems = mutableListOf<RawInterestItem>()
        val coOccurrences = mutableListOf<PostCoOccurrence>()
        val rawLinkTitles = mutableListOf<String>()
        val baseTimestamp = System.currentTimeMillis()

        try {
            ZipInputStream(BufferedInputStream(inputStream, ZIP_BUFFER_SIZE)).use { zipStream ->
                var entry: ZipEntry? = zipStream.nextEntry

                while (entry != null) {
                    if (isRelevantEntry(entry)) {
                        val entryName = entry.name.lowercase(Locale.ROOT)
                        val fileName = entryName.substringAfterLast('/').substringAfterLast('\\')
                        try {
                            when {
                                fileName == "liked_posts.json" -> {
                                    streamPostFile(
                                        zipStream = zipStream,
                                        hashtagCategory = CATEGORY_LIKED_HASHTAG,
                                        hashtagWeight = 2,
                                        ownerCategory = CATEGORY_LIKED_CREATOR,
                                        ownerWeight = 2,
                                        maxPosts = MAX_LIKED_POSTS_TO_STREAM,
                                        filterNegativeFeedback = false,
                                        rawItems = rawItems,
                                        coOccurrences = coOccurrences
                                    )
                                }
                                fileName == "saved_posts.json" -> {
                                    streamPostFile(
                                        zipStream = zipStream,
                                        hashtagCategory = CATEGORY_SAVED_HASHTAG,
                                        hashtagWeight = 4,
                                        ownerCategory = CATEGORY_POST_SALVATO,
                                        ownerWeight = 5,
                                        maxPosts = MAX_POSTS_PER_FILE,
                                        filterNegativeFeedback = false,
                                        rawItems = rawItems,
                                        coOccurrences = coOccurrences
                                    )
                                }
                                fileName == "saved_collections.json" -> {
                                    streamSavedCollections(zipStream, rawItems, coOccurrences)
                                }
                                fileName.contains("posts_you're_interested") ||
                                        fileName.contains("posts_you_re_interested") -> {
                                    streamPostFile(
                                        zipStream = zipStream,
                                        hashtagCategory = CATEGORY_INTERESTED_HASHTAG,
                                        hashtagWeight = 3,
                                        ownerCategory = CATEGORY_LIKED_CREATOR,
                                        ownerWeight = 3,
                                        maxPosts = MAX_POSTS_PER_FILE,
                                        filterNegativeFeedback = true,
                                        rawItems = rawItems,
                                        coOccurrences = coOccurrences
                                    )
                                }
                                fileName == "ads_viewed.json" -> {
                                    streamPostFile(
                                        zipStream = zipStream,
                                        hashtagCategory = CATEGORY_HASHTAG,
                                        hashtagWeight = 2,
                                        ownerCategory = CATEGORY_BRAND_VISUALIZZATO,
                                        ownerWeight = 2,
                                        maxPosts = MAX_POSTS_PER_FILE,
                                        filterNegativeFeedback = false,
                                        rawItems = rawItems,
                                        coOccurrences = coOccurrences
                                    )
                                }
                                fileName == "posts_viewed.json" || fileName == "videos_watched.json" -> {
                                    streamPostFile(
                                        zipStream = zipStream,
                                        hashtagCategory = CATEGORY_HASHTAG,
                                        hashtagWeight = 1,
                                        ownerCategory = CATEGORY_BRAND_VISUALIZZATO,
                                        ownerWeight = 1,
                                        maxPosts = MAX_PASSIVE_VIEWS_TO_STREAM,
                                        filterNegativeFeedback = false,
                                        rawItems = rawItems,
                                        coOccurrences = coOccurrences
                                    )
                                }
                                else -> {
                                    val jsonContent = readEntryContent(zipStream)
                                    val jsonElement = JsonParser.parseString(jsonContent)

                                    when {
                                        fileName == "word_or_phrase_searches.json" -> {
                                            parseStructuredItems(jsonElement, CATEGORY_RICERCA, weight = 5, isExplicitMetaTopic = false, rawItems)
                                        }
                                        fileName == "profile_searches.json" -> {
                                            parseStructuredItems(jsonElement, CATEGORY_PROFILO_CERCATO, weight = 5, isExplicitMetaTopic = false, rawItems)
                                        }
                                        fileName == "link_history.json" -> {
                                            parseLinkHistory(jsonElement, rawItems, rawLinkTitles)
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
        if (fileName.contains("see_less") || fileName.contains("ad_preferences")) return false
        if (fileName.contains("liked_comments")) return false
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
                fileName == "posts_viewed.json" ||
                fileName == "videos_watched.json" ||
                fileName.contains("posts_you're_interested") ||
                fileName.contains("posts_you_re_interested") ||
                fileName.contains("advertisers_using_your_activity") ||
                fileName == "saved_posts.json" ||
                fileName == "saved_collections.json" ||
                fileName == "liked_posts.json" ||
                fileName == "following.json" ||
                fileName == "locations_of_interest.json" ||
                fileName == "profile_based_in.json" ||
                RELEVANT_TOPIC_KEYWORDS.any { fileName.contains(it) }
    }

    /**
     * Legge in streaming puro tramite [JsonReader] (senza allocare alberi `JsonObject` né stringhe di
     * `Didascalia` / `URL` / `media`) i file di post Instagram (`liked_posts.json`, `saved_posts.json`,
     * `posts_you're_interested_or_not_interested_in.json`, `ads_viewed.json`, `posts_viewed.json`, `videos_watched.json`),
     * estraendo `timestamp`, `Hashtag` e `Titolare` anche quando annidati in `"Contenuti multimediali"`.
     */
    private fun streamPostFile(
        zipStream: ZipInputStream,
        hashtagCategory: String,
        hashtagWeight: Int,
        ownerCategory: String,
        ownerWeight: Int,
        maxPosts: Int,
        filterNegativeFeedback: Boolean,
        rawItems: MutableList<RawInterestItem>,
        coOccurrences: MutableList<PostCoOccurrence>
    ) {
        val reader = JsonReader(BufferedReader(InputStreamReader(NonClosingInputStream(zipStream), Charsets.UTF_8), ZIP_BUFFER_SIZE))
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
                        // Fallback legacy: estrae stringhe se non ci sono label_values
                        val el = JsonParser.parseReader(reader)
                        val extracted = mutableListOf<String>()
                        extractStringsFromElement(el, extracted)
                        extracted.forEach { v ->
                            if (v.trim().startsWith("#")) postHashtags.add(v) else postOwners.add(v)
                        }
                    }
                    else -> reader.skipValue() // Salta media, href, ecc. a costo zero!
                }
            }
            reader.endObject()

            if (filterNegativeFeedback && isNegative) return

            if (postOwners.isEmpty() && postHashtags.isEmpty() && !legacyTitle.isNullOrBlank()) {
                if (legacyTitle!!.trim().startsWith("#")) postHashtags.add(legacyTitle!!) else postOwners.add(legacyTitle!!)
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
    }

    /**
     * Legge un singolo blocco dentro `label_values` in streaming puro:
     * - salta immediatamente `Didascalia`, `URL`, `Brand partner`, `Titolo` senza allocare stringhe;
     * - rileva `Feedback` negativo (`Vedi meno` / `Not interested`);
     * - estrae `Hashtag` e `Titolare` anche se annidati dentro `"Contenuti multimediali"`.
     */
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
                    label = if (reader.peek() == JsonToken.STRING) reader.nextString() else { reader.skipValue(); null }
                }
                "title" -> {
                    title = if (reader.peek() == JsonToken.STRING) reader.nextString() else { reader.skipValue(); null }
                }
                "value" -> {
                    // Salta la stringa se il label già letto è Didascalia / URL / Titolo (risparmia megabyte di allocazioni!)
                    val lbl = label
                    if (lbl != null && (lbl.equals("Didascalia", ignoreCase = true) ||
                                lbl.equals("Caption", ignoreCase = true) ||
                                lbl.equals("URL", ignoreCase = true) ||
                                lbl.startsWith("URL ", ignoreCase = true) ||
                                lbl.equals("Titolo", ignoreCase = true))
                    ) {
                        reader.skipValue()
                    } else if (reader.peek() == JsonToken.STRING) {
                        value = reader.nextString()
                    } else {
                        reader.skipValue()
                    }
                }
                "dict" -> {
                    if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                        // In JSON `dict` può apparire PRIMA di `title` (come in Meta 2026: "dict": [...], "title": "Hashtag")!
                        // Leggiamo il dict in modo leggero raccogliendo sia eventuali blocchi annidati (Contenuti multimediali)
                        // sia le coppie Nome / Nome utente locali.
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
            val vLower = value!!.lowercase(Locale.ROOT)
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

    /**
     * Scansiona un array `dict` in streaming puro, supportando sia la struttura piatta
     * (`[{"dict": [{"label": "Nome", "value": "..."}]}]`) sia i blocchi annidati (`Contenuti multimediali`).
     */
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
                        innerLabel = if (reader.peek() == JsonToken.STRING) reader.nextString() else { reader.skipValue(); null }
                    }
                    "title" -> {
                        innerTitle = if (reader.peek() == JsonToken.STRING) reader.nextString() else { reader.skipValue(); null }
                    }
                    "value" -> {
                        val lbl = innerLabel
                        if (lbl != null && (lbl.equals("Didascalia", ignoreCase = true) ||
                                    lbl.equals("Caption", ignoreCase = true) ||
                                    lbl.equals("URL", ignoreCase = true) ||
                                    lbl.startsWith("URL ", ignoreCase = true) ||
                                    lbl.equals("Titolo", ignoreCase = true))
                        ) {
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

            // Se l'oggetto corrente ha un titolo esplicito ("Hashtag" / "Titolare", es. dentro Contenuti multimediali),
            // instrada subito i valori raccolti; altrimenti propagali verso l'alto al blocco contenitore.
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
                t.equals("Brand partner", ignoreCase = true) -> {
                    // Ignora brand partner
                }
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

    /**
     * Legge in streaming `saved_collections.json`:
     * 1. Estrae il nome di ciascuna collezione creata dall'utente (`"label": "Nome"` al 1° livello di `label_values`,
     *    es. `"lifestyle, travels"`, `"ricette"`, `"crafts"`) come segnale esplicito ad alto peso.
     * 2. Estrae gli hashtag e i titolari dai post contenuti nella collezione.
     */
    private fun streamSavedCollections(
        zipStream: ZipInputStream,
        rawItems: MutableList<RawInterestItem>,
        coOccurrences: MutableList<PostCoOccurrence>
    ) {
        streamTopLevelJsonItems(zipStream, maxItems = 200, skipNotInterestedKeys = false) { item ->
            if (!item.isJsonObject) return@streamTopLevelJsonItems
            val obj = item.asJsonObject
            val labelValues = obj.get("label_values")?.takeIf { it.isJsonArray }?.asJsonArray ?: return@streamTopLevelJsonItems

            var collectionName: String? = null
            var postsInCollection = 0

            for (lv in labelValues) {
                if (!lv.isJsonObject) continue
                val lvObj = lv.asJsonObject
                val label = lvObj.getStringOrNull("label")
                if (label != null && (label.equals("Nome", ignoreCase = true) || label.equals("Name", ignoreCase = true))) {
                    collectionName = lvObj.getStringOrNull("value")
                } else if (lvObj.has("dict") && lvObj.get("dict").isJsonArray) {
                    val postsDict = lvObj.getAsJsonArray("dict")
                    postsInCollection += postsDict.size()
                    for (postEntry in postsDict) {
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
                // Spezza eventuali collezioni multi-tema (es. "lifestyle, travels") in singoli macro-temi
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
    }

    /**
     * Itera gli elementi di un array JSON top-level (o degli array contenuti nell'oggetto radice)
     * in streaming tramite [JsonReader], senza caricare l'intero file JSON in memoria.
     */
    private fun streamTopLevelJsonItems(
        zipStream: ZipInputStream,
        maxItems: Int,
        skipNotInterestedKeys: Boolean,
        onItem: (JsonElement) -> Unit
    ) {
        val reader = JsonReader(BufferedReader(InputStreamReader(NonClosingInputStream(zipStream), Charsets.UTF_8)))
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
                while (reader.hasNext() && count < maxItems) {
                    val key = reader.nextName()
                    if (skipNotInterestedKeys && key.lowercase(Locale.ROOT).contains("not_interest")) {
                        reader.skipValue()
                        continue
                    }
                    if (reader.peek() == JsonToken.BEGIN_ARRAY) {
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
            }
            else -> Unit
        }
    }

    /**
     * Verifica se un elemento di `posts_you're_interested_or_not_interested_in.json` ha un feedback negativo
     * (es. `"Feedback": "Vedi meno"` o `"Not interested"`).
     */
    private fun hasNegativeFeedback(itemObj: JsonObject): Boolean {
        val labelValues = itemObj.get("label_values")?.takeIf { it.isJsonArray }?.asJsonArray ?: return false
        for (lv in labelValues) {
            if (!lv.isJsonObject) continue
            val obj = lv.asJsonObject
            val label = obj.getStringOrNull("label") ?: continue
            if (label.equals("Feedback", ignoreCase = true)) {
                val value = obj.getStringOrNull("value")?.lowercase(Locale.ROOT) ?: ""
                if (NEGATIVE_FEEDBACK_KEYWORDS.any { value.contains(it) }) {
                    return true
                }
            }
        }
        return false
    }

    /**
     * Naviga ricorsivamente un oggetto post Instagram (inclusi i blocchi annidati come `"Contenuti multimediali"`)
     * per estrarre tutti gli `Hashtag` e tutti i `Titolari` (`Nome` / `Nome utente`).
     */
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
                val title = obj.getStringOrNull("title") ?: obj.getStringOrNull("label") ?: ""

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

    /**
     * Parsing dedicato per `locations_of_interest.json` e `profile_based_in.json` sia nel formato
     * Meta 2026 (`label_values` -> `Luoghi di interesse` / `Luogo` con `Città` e `Area`) sia nei formati legacy.
     */
    private fun parseLocations(
        root: JsonElement,
        results: MutableList<RawInterestItem>,
        isPrimaryLocation: Boolean
    ) {
        val primaryWeight = if (isPrimaryLocation) 5 else 2
        var foundMeta2026 = false

        fun walkLocations(el: JsonElement) {
            when {
                el.isJsonArray -> el.asJsonArray.forEach { walkLocations(it) }
                el.isJsonObject -> {
                    val obj = el.asJsonObject
                    val label = compactor.fixMetaEncoding(obj.getStringOrNull("label") ?: "").lowercase(Locale.ROOT)
                    if (label.contains("spiegazione") || label.contains("explanation")) return

                    // Formato profile_based_in.json 2026: {"label": "Città", "value": "San Mauro Pascoli"}
                    if (label == "città" || label == "citta" || label == "city") {
                        obj.getStringOrNull("value")?.let {
                            results.add(RawInterestItem(CATEGORY_LOCATION, it, weightOverride = primaryWeight))
                            foundMeta2026 = true
                        }
                        return
                    }
                    if (label == "area" || label == "region" || label == "regione") {
                        obj.getStringOrNull("value")?.let {
                            results.add(RawInterestItem(CATEGORY_LOCATION, it, weightOverride = 1))
                            foundMeta2026 = true
                        }
                        return
                    }

                    // Formato locations_of_interest.json 2026: {"label": "Luoghi di interesse", "vec": [{"value": "..."}]}
                    if (obj.has("vec") && obj.get("vec").isJsonArray) {
                        for (vecItem in obj.getAsJsonArray("vec")) {
                            if (vecItem.isJsonObject) {
                                vecItem.asJsonObject.getStringOrNull("value")?.let {
                                    results.add(RawInterestItem(CATEGORY_LOCATION, it, weightOverride = primaryWeight))
                                    foundMeta2026 = true
                                }
                            } else if (vecItem.isJsonPrimitive && vecItem.asJsonPrimitive.isString) {
                                results.add(RawInterestItem(CATEGORY_LOCATION, vecItem.asString, weightOverride = primaryWeight))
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
            parseStructuredItems(root, CATEGORY_LOCATION, primaryWeight, isExplicitMetaTopic = false, results)
        }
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

    private fun extractNamesFromDict(element: JsonElement, includeUsername: Boolean): List<String> {
        val names = mutableListOf<String>()
        fun find(el: JsonElement) {
            when {
                el.isJsonObject -> {
                    val obj = el.asJsonObject
                    val label = obj.getStringOrNull("label")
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

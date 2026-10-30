package com.example.digitalwellbeign.data.parser

import android.content.ContentResolver
import android.net.Uri
import com.example.digitalwellbeign.data.local.UserInterestEntity
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * Parser per archivi GDPR (es. file .zip esportati da Instagram / Meta).
 * Esegue lo streaming delle entry del file ZIP senza decomprimere l'archivio su disco,
 * analizza la struttura reale dei file JSON di Meta/Instagram, applica un layer di
 * normalizzazione semantica e deduplicazione per cluster/prefissi, calcola la frequenza
 * di rilevanza e ordina gli interessi mettendo al vertice quelli più forti per l'utente.
 */
class GdprZipParser(private val contentResolver: ContentResolver) {

    companion object {
        /**
         * Parole chiave per identificare i file JSON rilevanti in fallback o percorsi noti.
         */
        private val RELEVANT_KEYWORDS = listOf(
            "your_topics",
            "ads_interests",
            "recommended_topics",
            "interests",
            "information_about_you"
        )

        /**
         * Nomi di chiavi o etichette generiche che non rappresentano un reale topic di interesse.
         */
        private val METADATA_KEYS = setOf(
            "topic",
            "interest",
            "interests",
            "interessi",
            "name",
            "value",
            "label",
            "title",
            "string_map_data",
            "label_values"
        )

        /**
         * Hashtag generici o pubblicitari da scartare sempre.
         */
        private val GENERIC_HASHTAGS = setOf(
            "adv", "ad", "perte", "foryou", "fyp", "viral", "reels", "reel", "post",
            "instagram", "ig", "sponsorizzato", "sponsored", "like", "follow", "love"
        )

        /**
         * Parole chiave per identificare brand e inserzionisti di interesse (sport, outdoor, passioni, brand noti).
         */
        private val BRAND_AFFINE_REGEX = Regex(
            """\b(bike|cycling|ciclismo|sport|endurance|outdoor|run|climb|ski|colnago|pinarello|specialized|canyon|trek|giant|orbea|wilier|rapha|castelli|assos|siroko|strava|garmin|whoop|decathlon|arc'?teryx|north face|la sportiva|weroad|football|calcio|f1|motorsport|ducati|moto|gym|fitness|trail|hiking|salomon|oakley|nike|adidas|puma)\b""",
            RegexOption.IGNORE_CASE
        )

        /**
         * Sigle societarie e agenzie di marketing generiche da escludere dai brand affini.
         */
        private val AGENCY_EXCLUSION_REGEX = Regex(
            """\b(srl|s\.r\.l|gmbh|llc|ltd|inc|agency|marketing|consulting|spa|s\.p\.a|bm|media)\b""",
            RegexOption.IGNORE_CASE
        )

        /**
         * Rumore tecnico e pagine di sistema da scartare.
         */
        private val TECHNICAL_NOISE_KEYWORDS = listOf(
            "facebook access",
            "android",
            "wi-fi",
            "wifi",
            "dispositivo mobile",
            "mobile device",
            "impostazioni",
            "centro assistenza",
            "help center",
            "cookie",
            "privacy policy",
            "terms of service",
            "termini di servizio",
            "accesso a facebook",
            "accesso al dispositivo"
        )

        /**
         * Suffissi comuni da rimuovere per estrarre la forma base più pulita.
         */
        private val COMMON_SUFFIX_REGEX = Regex(
            """(?:\s+|_|-)(?:official|italia|italy|it|world|club|life|love|prep|style|pics|photos|photography|racing|apparel|bicycles|bikes|bike)$""",
            RegexOption.IGNORE_CASE
        )

        /**
         * Set di suffissi comuni per la deduplicazione e accorpamento prefissi.
         */
        private val COMMON_SUFFIXES_SET = setOf(
            "official", "italia", "italy", "it", "world", "club", "life", "love",
            "prep", "style", "pics", "photos", "photography", "racing", "apparel",
            "bicycles", "bikes", "bike"
        )
    }

    /**
     * Rappresenta un'istanza grezza estratta dai file JSON prima della normalizzazione semantica.
     */
    private data class RawExtractedItem(
        val category: String,
        val rawTopic: String
    )

    /**
     * Esegue il parsing in streaming dell'archivio ZIP indicato dall'[uri],
     * estraendo tutti gli interessi dell'utente e restituendo una lista deduplicata
     * di [UserInterestEntity] pronta per essere salvata nel database Room.
     * L'operazione viene eseguita su [Dispatchers.IO].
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
     * Esegue il parsing in streaming da un [InputStream] ZIP aperto,
     * applicando la normalizzazione semantica e la deduplicazione per frequenza/rilevanza.
     */
    fun parseInterestsFromStream(inputStream: InputStream): List<UserInterestEntity> {
        val rawItems = mutableListOf<RawExtractedItem>()
        val now = System.currentTimeMillis()

        try {
            ZipInputStream(BufferedInputStream(inputStream)).use { zipStream ->
                var entry: ZipEntry? = zipStream.nextEntry

                while (entry != null) {
                    if (isRelevantEntry(entry)) {
                        val entryName = entry.name.lowercase(Locale.ROOT)
                        try {
                            val jsonContent = readEntryContent(zipStream)
                            val jsonElement = JsonParser.parseString(jsonContent)

                            when {
                                entryName.endsWith("word_or_phrase_searches.json") -> {
                                    parseWordOrPhraseSearches(jsonElement, rawItems)
                                }
                                entryName.endsWith("profile_searches.json") -> {
                                    parseProfileSearches(jsonElement, rawItems)
                                }
                                entryName.endsWith("link_history.json") -> {
                                    parseLinkHistory(jsonElement, rawItems)
                                }
                                entryName.endsWith("ads_viewed.json") ||
                                        entryName.contains("posts_you_re_interested") ||
                                        entryName.contains("posts_you're_interested") -> {
                                    parseAdsViewed(jsonElement, rawItems)
                                }
                                entryName.endsWith("advertisers_using_your_activity_or_information.json") -> {
                                    parseAdvertisers(jsonElement, rawItems)
                                }
                                entryName.endsWith("saved_posts.json") -> {
                                    parseSavedPosts(jsonElement, rawItems)
                                }
                                entryName.endsWith("following.json") -> {
                                    parseFollowing(jsonElement, rawItems)
                                }
                                entryName.endsWith("locations_of_interest.json") ||
                                        entryName.endsWith("profile_based_in.json") -> {
                                    parseLocations(jsonElement, rawItems)
                                }
                                else -> {
                                    // Fallback per your_topics.json, ads_interests.json, ecc.
                                    val category = extractCategory(entry.name)
                                    val topics = mutableListOf<String>()
                                    extractTopics(jsonElement, category, topics)
                                    topics.forEach { rawItems.add(RawExtractedItem(category, it)) }
                                }
                            }
                        } catch (_: Exception) {
                            // Ignora file JSON malformati o non analizzabili e continua con le altre entry
                        }
                    }
                    zipStream.closeEntry()
                    entry = zipStream.nextEntry
                }
            }
        } catch (_: Exception) {
            // Gestione di stream ZIP corrotti o interrotti prematuramente
        }

        // --- LAYER DI NORMALIZZAZIONE E DEDUPLICAZIONE SEMANTICA PER FREQUENZA ---
        return processAndDeduplicate(rawItems, now)
    }

    /**
     * Normalizza un topic testuale mappandolo al cluster semantico canonico appropriato
     * o ripulendolo da hashtag, emoji e suffissi ridondanti.
     */
    fun normalizeTopic(rawTopic: String, category: String): String? {
        val fixed = fixMetaEncoding(rawTopic)
        val cleaned = cleanRawString(fixed)
        if (cleaned.length < 2 || cleaned.length > 150) return null
        if (isTechnicalNoise(cleaned)) return null

        val lowerClean = cleaned.lowercase(Locale.ROOT)
        if (lowerClean in GENERIC_HASHTAGS || lowerClean == "perte" || lowerClean == "adv" || lowerClean == "ad") {
            return null
        }

        // Chiave normalizzata per il matching nei cluster
        val key = lowerClean.replace(" ", "").replace("-", "").replace("'", "")

        // 1. Strava
        if (key in setOf("strava", "stravacycling", "stravaclub")) {
            return "Strava"
        }

        // 2. Smart Trainer & Ciclismo Indoor (Magene/Elite)
        if (key in setOf(
                "magene", "magenet500", "wearemagenius", "biketrainer", "indoorcycling",
                "smarttrainer", "zwift", "elitecycling", "wahoofitness"
            )
        ) {
            return "Smart Trainer & Ciclismo Indoor (Magene/Elite)"
        }

        // 3. Gravel Bike
        if (key in setOf("gravel", "gravelbike", "gravelcycling", "gravelbikes", "avona32", "gravelgrinder")) {
            return "Gravel Bike"
        }

        // 4. Mountain Bike (MTB)
        if (key in setOf("mtb", "mtblife", "mtblove", "mountainbike", "mountainbikes", "amflowbikes", "amflow")) {
            return "Mountain Bike (MTB)"
        }

        // 5. Ciclismo su Strada
        if (key in setOf(
                "ciclismo", "cycling", "cyclinglife", "cyclingphotos", "cyclingpics",
                "cyclingstyle", "cyclingkit", "cyclingadventure", "cyclingphotography",
                "cyclinglifestyle", "roadcycling", "fromwhereiride", "velo", "vélo",
                "cycle", "cyclist", "bici", "ciclista", "bikelife", "ciclismosustrada",
                "bicidacorsa", "roadbike", "roadbikes"
            )
        ) {
            return "Ciclismo su Strada"
        }

        // 6. Triathlon & Ironman
        if (key in setOf("ironman", "ironmanprep", "ironmantri", "triathlon", "triathlete", "triathlonlife")) {
            return "Triathlon & Ironman"
        }

        // 7. Calcio
        if (key in setOf("calcio", "football", "seriea", "championsleague", "footballclub")) {
            return "Calcio"
        }

        // 8. Endurance & Nutrizione Sportiva
        if (key in setOf("endurance", "4e", "4endurance", "beyourbestyou", "nutrizionesportiva", "sportsnutrition")) {
            return "Endurance & Nutrizione Sportiva"
        }

        // Pulizia suffissi comuni (es. Decathlon Italia -> Decathlon, Rapha Racing -> Rapha)
        val withoutSuffix = cleaned.replace(COMMON_SUFFIX_REGEX, "").trim()
        val finalCandidate = if (withoutSuffix.length >= 2) withoutSuffix else cleaned

        return toTitleCase(finalCandidate)
    }

    /**
     * Raggruppa i topic per categoria, applica la deduplicazione per prefisso/contenimento,
     * calcola la frequenza di occorrenza e restituisce le entità ordinate per rilevanza decrescente.
     */
    private fun processAndDeduplicate(
        rawItems: List<RawExtractedItem>,
        now: Long
    ): List<UserInterestEntity> {
        // 1. Raggruppa e conta le occorrenze per (categoria, topic normalizzato)
        val normalizedByCat = mutableMapOf<String, MutableMap<String, Int>>()

        for (item in rawItems) {
            val norm = normalizeTopic(item.rawTopic, item.category) ?: continue
            val catMap = normalizedByCat.getOrPut(item.category) { mutableMapOf() }
            catMap[norm] = (catMap[norm] ?: 0) + 1
        }

        // 2. Accorpamento per prefisso/contenimento (es. "Magene" e "MageneT500", "Decathlon" e "Decathlon Store")
        val finalEntities = mutableListOf<UserInterestEntity>()

        for ((category, countMap) in normalizedByCat) {
            val sortedKeys = countMap.keys.sortedBy { it.length } // Più corti prima come base
            val merged = mutableMapOf<String, Int>()

            for (key in sortedKeys) {
                val count = countMap[key] ?: 0
                val existingBase = merged.keys.firstOrNull { base ->
                    if (base.equals(key, ignoreCase = true)) {
                        true
                    } else if (base.length >= 3 && key.length > base.length && key.startsWith(base, ignoreCase = true)) {
                        val remainder = key.substring(base.length).trim().lowercase(Locale.ROOT)
                        remainder.isEmpty() ||
                                key[base.length] == ' ' ||
                                key[base.length] == '_' ||
                                key[base.length] == '-' ||
                                remainder.all { it.isDigit() } ||
                                remainder in COMMON_SUFFIXES_SET ||
                                (remainder.startsWith("t") && remainder.substring(1).all { it.isDigit() })
                    } else {
                        false
                    }
                }
                if (existingBase != null) {
                    merged[existingBase] = (merged[existingBase] ?: 0) + count
                } else {
                    merged[key] = count
                }
            }

            // Ordina per frequenza (occorrenze) decrescente
            var categoryItems = merged.entries.sortedByDescending { it.value }

            // Limiti specifici per categoria
            categoryItems = when (category) {
                "Brand Visualizzato", "Brand Affine" -> categoryItems.take(30)
                "Luogo di Interesse" -> categoryItems.take(8)
                else -> categoryItems
            }

            for (entry in categoryItems) {
                val count = entry.value
                // Assegna extractedAt proporzionale al count per riflettere la rilevanza anche in Room
                finalEntities.add(
                    UserInterestEntity(
                        category = category,
                        topic = entry.key,
                        extractedAt = now + (count * 1000L)
                    )
                )
            }
        }

        // Ordina prioritariamente per importanza della categoria e poi per frequenza decrescente
        return finalEntities.sortedWith(
            compareBy<UserInterestEntity> { getCategoryPriority(it.category) }
                .thenByDescending { it.extractedAt }
                .thenBy { it.topic }
        )
    }

    /**
     * Priorità d'ordine delle categorie da visualizzare in UI.
     */
    private fun getCategoryPriority(category: String): Int = when (category) {
        "Interesse (Hashtag)" -> 1
        "Ricerca" -> 2
        "Profilo Cercato" -> 3
        "Link Visitato" -> 4
        "Brand Affine" -> 5
        "Brand Visualizzato" -> 6
        "Post Salvato" -> 7
        "Account Seguito" -> 8
        "your_topics" -> 9
        "ads_interests" -> 10
        "Luogo di Interesse" -> 99
        else -> 50
    }

    /**
     * Rimuove #, @, emoji e caratteri speciali non alfanumerici.
     */
    private fun cleanRawString(input: String): String {
        var s = input.trim()
        while (s.startsWith("#") || s.startsWith("@")) {
            s = s.substring(1).trim()
        }
        val sb = StringBuilder()
        for (ch in s) {
            if (ch.isLetterOrDigit() || ch == ' ' || ch == '-' || ch == '\'' || ch == '&' || ch == '/' || ch == '(' || ch == ')') {
                sb.append(ch)
            } else if (ch == '_' || ch == '.') {
                sb.append(' ')
            }
        }
        return sb.toString().replace(Regex("""\s+"""), " ").trim()
    }

    /**
     * Converte una stringa in Title Case elegante.
     */
    private fun toTitleCase(input: String): String {
        return input.split(" ")
            .filter { it.isNotBlank() }
            .joinToString(" ") { word ->
                word.lowercase(Locale.ROOT).replaceFirstChar {
                    if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString()
                }
            }
    }

    /**
     * Verifica se una [ZipEntry] corrisponde a un file .json rilevante per l'estrazione.
     */
    private fun isRelevantEntry(entry: ZipEntry): Boolean {
        if (entry.isDirectory) return false
        val name = entry.name.lowercase(Locale.ROOT)
        if (!name.endsWith(".json")) return false
        if (name.contains("other_categories_used_to_reach_you")) return false

        return name.contains("word_or_phrase_searches") ||
                name.contains("profile_searches") ||
                name.contains("link_history") ||
                name.contains("ads_viewed") ||
                name.contains("posts_you") ||
                name.contains("advertisers_using_your_activity") ||
                name.contains("saved_posts") ||
                name.contains("following") ||
                name.contains("locations_of_interest") ||
                name.contains("profile_based_in") ||
                RELEVANT_KEYWORDS.any { name.contains(it) }
    }

    /**
     * 1. Ricerche testuali recenti: searches_keyword -> string_map_data -> Search -> value.
     */
    private fun parseWordOrPhraseSearches(root: JsonElement, results: MutableList<RawExtractedItem>) {
        val rootObj = if (root.isJsonObject) root.asJsonObject else return
        val searches = rootObj.getAsJsonArray("searches_keyword") ?: return

        for (item in searches) {
            if (!item.isJsonObject) continue
            val stringMap = item.asJsonObject.getAsJsonObject("string_map_data") ?: continue
            for ((_, valObj) in stringMap.entrySet()) {
                if (valObj.isJsonObject) {
                    val rawValue = valObj.asJsonObject.get("value")?.let {
                        if (it.isJsonPrimitive && it.asJsonPrimitive.isString) it.asString else null
                    }
                    if (rawValue != null) {
                        results.add(RawExtractedItem("Ricerca", rawValue))
                    }
                }
            }
        }
    }

    /**
     * 2. Ricerche di profili recenti: searches_user -> title.
     */
    private fun parseProfileSearches(root: JsonElement, results: MutableList<RawExtractedItem>) {
        val rootObj = if (root.isJsonObject) root.asJsonObject else return
        val searches = rootObj.getAsJsonArray("searches_user") ?: return

        for (item in searches) {
            if (!item.isJsonObject) continue
            val rawTitle = item.asJsonObject.get("title")?.let {
                if (it.isJsonPrimitive && it.asJsonPrimitive.isString) it.asString else null
            }
            if (rawTitle != null) {
                results.add(RawExtractedItem("Profilo Cercato", rawTitle))
            }
        }
    }

    /**
     * 3. Cronologia link visitati: array con label_values -> "Titolo della pagina del sito web che hai visitato".
     */
    private fun parseLinkHistory(root: JsonElement, results: MutableList<RawExtractedItem>) {
        val array = when {
            root.isJsonArray -> root.asJsonArray
            root.isJsonObject -> {
                root.asJsonObject.entrySet().firstOrNull { it.value.isJsonArray }?.value?.asJsonArray
            }
            else -> null
        } ?: return

        for (item in array) {
            if (!item.isJsonObject) continue
            val labelValues = item.asJsonObject.getAsJsonArray("label_values") ?: continue
            for (entry in labelValues) {
                if (!entry.isJsonObject) continue
                val obj = entry.asJsonObject
                val label = obj.get("label")?.let {
                    if (it.isJsonPrimitive && it.asJsonPrimitive.isString) it.asString else null
                } ?: ""

                if (label.contains("Titolo della pagina", ignoreCase = true) || label.contains("Page title", ignoreCase = true)) {
                    val rawValue = obj.get("value")?.let {
                        if (it.isJsonPrimitive && it.asJsonPrimitive.isString) it.asString else null
                    }
                    if (rawValue != null) {
                        results.add(RawExtractedItem("Link Visitato", rawValue))
                    }
                }
            }
        }
    }

    /**
     * 4. Inserzioni visualizzate: label_values -> blocco "Hashtag" e blocco "Titolare".
     */
    private fun parseAdsViewed(root: JsonElement, results: MutableList<RawExtractedItem>) {
        val array = when {
            root.isJsonArray -> root.asJsonArray
            root.isJsonObject -> {
                root.asJsonObject.entrySet().firstOrNull { it.value.isJsonArray }?.value?.asJsonArray
            }
            else -> null
        } ?: return

        for (item in array) {
            if (!item.isJsonObject) continue
            val labelValues = item.asJsonObject.getAsJsonArray("label_values") ?: continue

            for (block in labelValues) {
                if (!block.isJsonObject) continue
                val blockObj = block.asJsonObject
                val title = blockObj.get("title")?.let {
                    if (it.isJsonPrimitive && it.asJsonPrimitive.isString) it.asString else null
                } ?: ""

                if (title.equals("Hashtag", ignoreCase = true)) {
                    val names = extractNamesFromDict(blockObj)
                    for (rawName in names) {
                        results.add(RawExtractedItem("Interesse (Hashtag)", rawName))
                    }
                } else if (title.equals("Titolare", ignoreCase = true)) {
                    val names = extractNamesFromDict(blockObj)
                    for (rawName in names) {
                        results.add(RawExtractedItem("Brand Visualizzato", rawName))
                    }
                }
            }
        }
    }

    /**
     * Naviga ricorsivamente le strutture dict annidate per estrarre i valori associati a label="Nome".
     */
    private fun extractNamesFromDict(element: JsonElement): List<String> {
        val names = mutableListOf<String>()
        fun find(el: JsonElement) {
            when {
                el.isJsonObject -> {
                    val obj = el.asJsonObject
                    val label = obj.get("label")?.let {
                        if (it.isJsonPrimitive && it.asJsonPrimitive.isString) it.asString else null
                    }
                    val value = obj.get("value")?.let {
                        if (it.isJsonPrimitive && it.asJsonPrimitive.isString) it.asString else null
                    }
                    if (label != null && (label.equals("Nome", ignoreCase = true) || label.equals("Name", ignoreCase = true)) && value != null) {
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

    /**
     * 5. Brand e inserzionisti affini: label_values -> array vec -> "value".
     */
    private fun parseAdvertisers(root: JsonElement, results: MutableList<RawExtractedItem>) {
        val candidates = mutableListOf<String>()

        fun extractVecValues(el: JsonElement) {
            when {
                el.isJsonObject -> {
                    val obj = el.asJsonObject
                    if (obj.has("vec") && obj.get("vec").isJsonArray) {
                        for (item in obj.getAsJsonArray("vec")) {
                            if (item.isJsonObject && item.asJsonObject.has("value")) {
                                val v = item.asJsonObject.get("value")
                                if (v.isJsonPrimitive && v.asJsonPrimitive.isString) {
                                    candidates.add(v.asString)
                                }
                            }
                        }
                    }
                    if (obj.has("advertiser_name") && obj.get("advertiser_name").isJsonPrimitive) {
                        candidates.add(obj.get("advertiser_name").asString)
                    }
                    for ((_, child) in obj.entrySet()) {
                        extractVecValues(child)
                    }
                }
                el.isJsonArray -> {
                    for (child in el.asJsonArray) {
                        extractVecValues(child)
                    }
                }
            }
        }
        extractVecValues(root)

        val affinityBrands = mutableListOf<String>()
        val cleanBrands = mutableListOf<String>()

        for (raw in candidates) {
            val fixed = fixMetaEncoding(raw).trim()
            if (!isValidString(fixed) || isTechnicalNoise(fixed)) continue
            // Esclude agenzie di marketing
            if (AGENCY_EXCLUSION_REGEX.containsMatchIn(fixed)) continue
            // Esclude caratteri non latini
            if (fixed.any { it.code > 591 }) continue

            if (BRAND_AFFINE_REGEX.containsMatchIn(fixed)) {
                affinityBrands.add(fixed)
            } else {
                cleanBrands.add(fixed)
            }
        }

        // Priorità ai brand affini; completa con brand puliti fino a 30
        val selected = (affinityBrands + cleanBrands).distinctBy { it.lowercase(Locale.ROOT) }.take(30)
        selected.forEach { results.add(RawExtractedItem("Brand Affine", it)) }
    }

    /**
     * 6. Post salvati: estrae autori / titoli dei post salvati.
     */
    private fun parseSavedPosts(root: JsonElement, results: MutableList<RawExtractedItem>) {
        val array = when {
            root.isJsonArray -> root.asJsonArray
            root.isJsonObject -> {
                root.asJsonObject.entrySet().firstOrNull { it.value.isJsonArray }?.value?.asJsonArray
            }
            else -> null
        } ?: return

        for (item in array.take(30)) {
            if (!item.isJsonObject) continue
            val obj = item.asJsonObject
            val title = obj.get("title")?.let {
                if (it.isJsonPrimitive && it.asJsonPrimitive.isString) it.asString else null
            }
            if (title != null) {
                results.add(RawExtractedItem("Post Salvato", title))
            }
        }
    }

    /**
     * 7. Account seguiti: estrae i profili seguiti (relationships_following -> title).
     */
    private fun parseFollowing(root: JsonElement, results: MutableList<RawExtractedItem>) {
        val array = when {
            root.isJsonArray -> root.asJsonArray
            root.isJsonObject -> {
                root.asJsonObject.getAsJsonArray("relationships_following")
                    ?: root.asJsonObject.entrySet().firstOrNull { it.value.isJsonArray }?.value?.asJsonArray
            }
            else -> null
        } ?: return

        for (item in array.take(30)) {
            if (!item.isJsonObject) continue
            val obj = item.asJsonObject
            var profile = obj.get("title")?.let {
                if (it.isJsonPrimitive && it.asJsonPrimitive.isString) it.asString else null
            }
            if (profile == null && obj.has("string_list_data") && obj.get("string_list_data").isJsonArray) {
                val sld = obj.getAsJsonArray("string_list_data")
                if (sld.size() > 0 && sld[0].isJsonObject) {
                    profile = sld[0].asJsonObject.get("value")?.let {
                        if (it.isJsonPrimitive && it.asJsonPrimitive.isString) it.asString else null
                    }
                }
            }
            if (profile != null) {
                results.add(RawExtractedItem("Account Seguito", profile))
            }
        }
    }

    /**
     * 8. Luoghi e città.
     */
    private fun parseLocations(root: JsonElement, results: MutableList<RawExtractedItem>) {
        val extracted = mutableListOf<String>()
        extractTopics(root, "locations", extracted)
        extracted.forEach { results.add(RawExtractedItem("Luogo di Interesse", it)) }
    }

    /**
     * Estrae la categoria dal percorso dell'entry, usando il nome del file JSON senza estensione.
     */
    private fun extractCategory(entryName: String): String {
        val fileName = entryName.substringAfterLast('/').substringAfterLast('\\')
        return fileName.substringBeforeLast('.', missingDelimiterValue = fileName)
    }

    /**
     * Legge l'intero contenuto della singola [ZipEntry] corrente senza chiudere lo [ZipInputStream] principale.
     */
    private fun readEntryContent(zipStream: ZipInputStream): String {
        val outputStream = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var bytesRead: Int
        while (zipStream.read(buffer).also { bytesRead = it } != -1) {
            outputStream.write(buffer, 0, bytesRead)
        }
        return outputStream.toString(Charsets.UTF_8.name())
    }

    /**
     * Funzione ricorsiva di fallback che analizza un [JsonElement] per estrarre i valori testuali
     * degli interessi da dump generici di Meta.
     */
    private fun extractTopics(
        element: JsonElement,
        category: String,
        collector: MutableList<String>
    ) {
        when {
            element.isJsonArray -> {
                for (item in element.asJsonArray) {
                    if (item.isJsonPrimitive && item.asJsonPrimitive.isString) {
                        val fixed = fixMetaEncoding(item.asString)
                        if (isValidTopic(fixed, category)) {
                            collector.add(fixed)
                        }
                    } else if (item.isJsonObject || item.isJsonArray) {
                        extractTopics(item, category, collector)
                    }
                }
            }
            element.isJsonObject -> {
                val obj = element.asJsonObject
                val isContainer = obj.has("string_map_data") || obj.has("label_values")

                if (!isContainer) {
                    val candidate = when {
                        obj.has("value") && obj.get("value").isJsonPrimitive && obj.get("value").asJsonPrimitive.isString -> {
                            obj.get("value").asString
                        }
                        obj.has("title") && obj.get("title").isJsonPrimitive && obj.get("title").asJsonPrimitive.isString -> {
                            obj.get("title").asString
                        }
                        obj.has("name") && obj.get("name").isJsonPrimitive && obj.get("name").asJsonPrimitive.isString -> {
                            obj.get("name").asString
                        }
                        else -> null
                    }

                    if (candidate != null) {
                        val fixed = fixMetaEncoding(candidate)
                        if (isValidTopic(fixed, category)) {
                            collector.add(fixed)
                        }
                    }
                }

                // Esplora ricorsivamente tutti i sotto-elementi oggetto o array
                for ((_, child) in obj.entrySet()) {
                    if (child.isJsonObject || child.isJsonArray) {
                        extractTopics(child, category, collector)
                    }
                }
            }
        }
    }

    /**
     * Valida se una stringa è un testo valido (non vuoto, non url, non numero puro, lunghezza valida).
     */
    private fun isValidString(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.length < 2 || trimmed.length > 150) return false

        // Ignora URL
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return false
        }

        // Ignora timestamp, date numeriche o sole cifre
        if (trimmed.all { it.isDigit() || it.isWhitespace() || it == '-' || it == ':' || it == '.' }) {
            if (trimmed.any { it.isDigit() }) return false
        }

        // Ignora valori booleani
        if (trimmed.equals("true", ignoreCase = true) || trimmed.equals("false", ignoreCase = true)) {
            return false
        }

        return true
    }

    /**
     * Verifica se una stringa è rumore tecnico di sistema.
     */
    private fun isTechnicalNoise(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        return TECHNICAL_NOISE_KEYWORDS.any { lower.contains(it) }
    }

    /**
     * Valida se una stringa estratta può rappresentare un interesse o topic utente valido.
     */
    private fun isValidTopic(text: String, category: String): Boolean {
        if (!isValidString(text) || isTechnicalNoise(text)) return false

        // Ignora etichette generiche dei metadati
        val lower = text.trim().lowercase(Locale.ROOT)
        if (lower in METADATA_KEYS) return false

        // Ignora stringhe che coincidono con il titolo del file / categoria
        val normalizedTrimmed = lower.replace(" ", "_").replace("-", "_")
        val normalizedCategory = category.lowercase(Locale.ROOT).replace(" ", "_").replace("-", "_")
        if (normalizedTrimmed == normalizedCategory) return false

        return true
    }

    /**
     * Corregge il noto problema di Mojibake presente negli export dati di Meta/Instagram.
     */
    fun fixMetaEncoding(input: String): String {
        if (input.isEmpty() || input.any { it.code > 255 }) {
            return input
        }

        return try {
            val bytes = input.toByteArray(Charsets.ISO_8859_1)
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: Exception) {
            input
        }
    }
}

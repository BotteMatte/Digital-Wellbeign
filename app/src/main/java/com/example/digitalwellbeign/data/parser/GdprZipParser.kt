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
 * Esegue lo streaming delle entry del file ZIP senza decomprimere l'intero archivio su disco,
 * analizza la struttura reale dei file JSON di Meta/Instagram (ricerche, link history,
 * hashtag inserzioni, brand affini, post salvati, following e luoghi), filtra il rumore tecnico
 * e corregge le sequenze testuali affette dal noto Mojibake.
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
         * Hashtag generici o pubblicitari da scartare.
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
    }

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
     * scorrendo le singole [ZipEntry] senza estrarre i file su disco.
     */
    fun parseInterestsFromStream(inputStream: InputStream): List<UserInterestEntity> {
        val extractedInterests = mutableListOf<UserInterestEntity>()

        try {
            ZipInputStream(BufferedInputStream(inputStream)).use { zipStream ->
                var entry: ZipEntry? = zipStream.nextEntry
                val now = System.currentTimeMillis()

                while (entry != null) {
                    if (isRelevantEntry(entry)) {
                        val entryName = entry.name.lowercase(Locale.ROOT)
                        try {
                            val jsonContent = readEntryContent(zipStream)
                            val jsonElement = JsonParser.parseString(jsonContent)

                            val entryInterests: List<UserInterestEntity> = when {
                                entryName.endsWith("word_or_phrase_searches.json") -> {
                                    parseWordOrPhraseSearches(jsonElement, now)
                                }
                                entryName.endsWith("profile_searches.json") -> {
                                    parseProfileSearches(jsonElement, now)
                                }
                                entryName.endsWith("link_history.json") -> {
                                    parseLinkHistory(jsonElement, now)
                                }
                                entryName.endsWith("ads_viewed.json") ||
                                        entryName.contains("posts_you_re_interested") ||
                                        entryName.contains("posts_you're_interested") -> {
                                    parseAdsViewed(jsonElement, now)
                                }
                                entryName.endsWith("advertisers_using_your_activity_or_information.json") -> {
                                    parseAdvertisers(jsonElement, now)
                                }
                                entryName.endsWith("saved_posts.json") -> {
                                    parseSavedPosts(jsonElement, now)
                                }
                                entryName.endsWith("following.json") -> {
                                    parseFollowing(jsonElement, now)
                                }
                                entryName.endsWith("locations_of_interest.json") ||
                                        entryName.endsWith("profile_based_in.json") -> {
                                    parseLocations(jsonElement, now)
                                }
                                else -> {
                                    // Fallback per file standard (es. your_topics.json, ads_interests.json)
                                    val category = extractCategory(entry.name)
                                    val topics = mutableListOf<String>()
                                    extractTopics(jsonElement, category, topics)
                                    topics.map { topic ->
                                        UserInterestEntity(
                                            category = category,
                                            topic = topic,
                                            extractedAt = now
                                        )
                                    }
                                }
                            }
                            extractedInterests.addAll(entryInterests)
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

        // Deduplica per categoria e topic (case-insensitive) preservando l'ordine
        return extractedInterests.distinctBy {
            "${it.category.lowercase(Locale.ROOT)}:${it.topic.trim().lowercase(Locale.ROOT)}"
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
     * Categoria = "Ricerca"
     */
    private fun parseWordOrPhraseSearches(root: JsonElement, now: Long): List<UserInterestEntity> {
        val results = mutableListOf<UserInterestEntity>()
        val rootObj = if (root.isJsonObject) root.asJsonObject else return results
        val searches = rootObj.getAsJsonArray("searches_keyword") ?: return results

        for (item in searches) {
            if (!item.isJsonObject) continue
            val stringMap = item.asJsonObject.getAsJsonObject("string_map_data") ?: continue
            for ((_, valObj) in stringMap.entrySet()) {
                if (valObj.isJsonObject) {
                    val rawValue = valObj.asJsonObject.get("value")?.let {
                        if (it.isJsonPrimitive && it.asJsonPrimitive.isString) it.asString else null
                    }
                    if (rawValue != null) {
                        val fixed = fixMetaEncoding(rawValue).trim()
                        if (isValidString(fixed) && !isTechnicalNoise(fixed)) {
                            results.add(UserInterestEntity(category = "Ricerca", topic = fixed, extractedAt = now))
                        }
                    }
                }
            }
        }
        return results
    }

    /**
     * 2. Ricerche di profili recenti: searches_user -> title.
     * Categoria = "Profilo Cercato"
     */
    private fun parseProfileSearches(root: JsonElement, now: Long): List<UserInterestEntity> {
        val results = mutableListOf<UserInterestEntity>()
        val rootObj = if (root.isJsonObject) root.asJsonObject else return results
        val searches = rootObj.getAsJsonArray("searches_user") ?: return results

        for (item in searches) {
            if (!item.isJsonObject) continue
            val rawTitle = item.asJsonObject.get("title")?.let {
                if (it.isJsonPrimitive && it.asJsonPrimitive.isString) it.asString else null
            }
            if (rawTitle != null) {
                val fixed = fixMetaEncoding(rawTitle).trim()
                if (isValidString(fixed) && !isTechnicalNoise(fixed)) {
                    results.add(UserInterestEntity(category = "Profilo Cercato", topic = fixed, extractedAt = now))
                }
            }
        }
        return results
    }

    /**
     * 3. Cronologia link visitati: array con label_values -> "Titolo della pagina del sito web che hai visitato".
     * Categoria = "Link Visitato"
     */
    private fun parseLinkHistory(root: JsonElement, now: Long): List<UserInterestEntity> {
        val results = mutableListOf<UserInterestEntity>()
        val array = when {
            root.isJsonArray -> root.asJsonArray
            root.isJsonObject -> {
                root.asJsonObject.entrySet().firstOrNull { it.value.isJsonArray }?.value?.asJsonArray
            }
            else -> null
        } ?: return results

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
                        val fixed = fixMetaEncoding(rawValue).trim()
                        if (isValidString(fixed) && !isTechnicalNoise(fixed)) {
                            results.add(UserInterestEntity(category = "Link Visitato", topic = fixed, extractedAt = now))
                        }
                    }
                }
            }
        }
        return results
    }

    /**
     * 4. Inserzioni visualizzate: label_values -> blocco "Hashtag" (Interesse Hashtag) e blocco "Titolare" (Brand Visualizzato).
     */
    private fun parseAdsViewed(root: JsonElement, now: Long): List<UserInterestEntity> {
        val results = mutableListOf<UserInterestEntity>()
        val array = when {
            root.isJsonArray -> root.asJsonArray
            root.isJsonObject -> {
                root.asJsonObject.entrySet().firstOrNull { it.value.isJsonArray }?.value?.asJsonArray
            }
            else -> null
        } ?: return results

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
                        val clean = fixMetaEncoding(rawName).trim().removePrefix("#").trim()
                        if (clean.lowercase(Locale.ROOT) !in GENERIC_HASHTAGS && isValidString(clean) && !isTechnicalNoise(clean)) {
                            results.add(UserInterestEntity(category = "Interesse (Hashtag)", topic = clean, extractedAt = now))
                        }
                    }
                } else if (title.equals("Titolare", ignoreCase = true)) {
                    val names = extractNamesFromDict(blockObj)
                    for (rawName in names) {
                        val clean = fixMetaEncoding(rawName).trim()
                        if (isValidString(clean) && !isTechnicalNoise(clean)) {
                            results.add(UserInterestEntity(category = "Brand Visualizzato", topic = clean, extractedAt = now))
                        }
                    }
                }
            }
        }
        return results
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
     * Categoria = "Brand Affine" (filtrati per affinità e pulizia da agenzie di marketing generiche).
     */
    private fun parseAdvertisers(root: JsonElement, now: Long): List<UserInterestEntity> {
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
            // Esclude rumore e agenzie di marketing
            if (AGENCY_EXCLUSION_REGEX.containsMatchIn(fixed)) continue
            // Esclude caratteri non latini (es. arabo, cirillico, ideogrammi)
            if (fixed.any { it.code > 591 }) continue

            if (BRAND_AFFINE_REGEX.containsMatchIn(fixed)) {
                affinityBrands.add(fixed)
            } else {
                cleanBrands.add(fixed)
            }
        }

        // Priorità ai brand con keyword affini; completa con i brand puliti fino a un massimo di 30
        val selected = (affinityBrands + cleanBrands).distinctBy { it.lowercase(Locale.ROOT) }.take(30)
        return selected.map {
            UserInterestEntity(category = "Brand Affine", topic = it, extractedAt = now)
        }
    }

    /**
     * 6. Post salvati: estrae autori / titoli dei post salvati.
     * Categoria = "Post Salvato"
     */
    private fun parseSavedPosts(root: JsonElement, now: Long): List<UserInterestEntity> {
        val results = mutableListOf<UserInterestEntity>()
        val array = when {
            root.isJsonArray -> root.asJsonArray
            root.isJsonObject -> {
                root.asJsonObject.entrySet().firstOrNull { it.value.isJsonArray }?.value?.asJsonArray
            }
            else -> null
        } ?: return results

        for (item in array.take(30)) {
            if (!item.isJsonObject) continue
            val obj = item.asJsonObject
            val title = obj.get("title")?.let {
                if (it.isJsonPrimitive && it.asJsonPrimitive.isString) it.asString else null
            }
            if (title != null) {
                val fixed = fixMetaEncoding(title).trim()
                if (isValidString(fixed) && !isTechnicalNoise(fixed)) {
                    results.add(UserInterestEntity(category = "Post Salvato", topic = fixed, extractedAt = now))
                }
            }
        }
        return results
    }

    /**
     * 7. Account seguiti: estrae i profili seguiti (relationships_following -> title).
     * Categoria = "Account Seguito"
     */
    private fun parseFollowing(root: JsonElement, now: Long): List<UserInterestEntity> {
        val results = mutableListOf<UserInterestEntity>()
        val array = when {
            root.isJsonArray -> root.asJsonArray
            root.isJsonObject -> {
                root.asJsonObject.getAsJsonArray("relationships_following")
                    ?: root.asJsonObject.entrySet().firstOrNull { it.value.isJsonArray }?.value?.asJsonArray
            }
            else -> null
        } ?: return results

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
                val fixed = fixMetaEncoding(profile).trim()
                if (isValidString(fixed) && !isTechnicalNoise(fixed)) {
                    results.add(UserInterestEntity(category = "Account Seguito", topic = fixed, extractedAt = now))
                }
            }
        }
        return results
    }

    /**
     * 8. Luoghi e città: limita al massimo a 5-8 località per non intasare la lista.
     * Categoria = "Luogo di Interesse"
     */
    private fun parseLocations(root: JsonElement, now: Long): List<UserInterestEntity> {
        val extracted = mutableListOf<String>()
        extractTopics(root, "locations", extracted)
        return extracted
            .map { fixMetaEncoding(it).trim() }
            .filter { isValidString(it) && !isTechnicalNoise(it) }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .take(8)
            .map { UserInterestEntity(category = "Luogo di Interesse", topic = it, extractedAt = now) }
    }

    /**
     * Estrae la categoria dal percorso dell'entry, usando il nome del file JSON senza estensione.
     * Gestisce separatori di percorso sia Unix (/) che Windows (\).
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
     * Negli export Meta, le sequenze UTF-8 sono state spesso scritte interpretando i singoli byte
     * come caratteri ISO-8859-1 (es. "CaffÃ¨" al posto di "Caffè").
     * Questa funzione riconverte la stringa nei byte originali ISO-8859-1 e li decodifica in UTF-8.
     * Se la stringa non contiene sequenze malformate o include già caratteri fuori dall'intervallo Latin-1,
     * viene restituita inalterata.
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

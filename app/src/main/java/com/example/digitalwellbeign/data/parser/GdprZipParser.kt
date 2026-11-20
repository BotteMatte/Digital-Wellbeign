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
        const val CATEGORY_LINK_VISITATO = "Link Visitato"
        const val CATEGORY_HASHTAG = "Interesse (Hashtag)"
        const val CATEGORY_BRAND = "Brand & Inserzionisti"
        const val CATEGORY_LOCATION = "Luogo di Interesse"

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
         * Hashtag generici o pubblicitari privi di valore semantico da scartare sempre.
         */
        private val GENERIC_HASHTAGS = setOf(
            "adv", "ad", "ads", "perte", "foryou", "foryoupage", "fyp", "viral", "viralvideos",
            "viralpost", "reels", "reel", "reelsinstagram", "reelitfeelit", "reelsvideo",
            "post", "instagram", "ig", "insta", "instagood", "instadaily", "instalike",
            "instamood", "sponsorizzato", "sponsored", "supplied", "gifted", "like", "likes",
            "likeforlikes", "like4like", "follow", "followme", "followforfollow", "f4f",
            "love", "photooftheday", "picoftheday", "explore", "explorepage", "esplora",
            "trending", "trend", "new", "newpost", "bestoftheday", "happy", "smile",
            "me", "cute", "tbt", "repost", "bhfyp", "ootd"
        )

        /**
         * Parole chiave per identificare brand e inserzionisti di interesse (sport, outdoor, passioni, brand noti).
         */
        private val BRAND_AFFINE_REGEX = Regex(
            """\b(bike|cycling|ciclismo|sport|endurance|outdoor|run|climb|ski|colnago|pinarello|specialized|canyon|trek|giant|orbea|wilier|bianchi|scott|bmc|cervelo|factor|rapha|castelli|assos|siroko|pas normal|maap|gobik|santini|alé|strava|garmin|whoop|wahoo|magene|elite|decathlon|arc'?teryx|north face|la sportiva|salomon|salewa|patagonia|weroad|football|calcio|f1|motorsport|ducati|ferrari|moto|gym|fitness|trail|hiking|oakley|poc|kask|met|fizik|selle italia|shimano|sram|campagnolo|vittoria|pirelli|continental|nike|adidas|puma|asics|hoka|saucony|brooks|enervit|namedsport|maurten)\b""",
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
            "accesso al dispositivo",
            "login",
            "account center",
            "centro gestione account"
        )

        /**
         * Suffissi comuni di brand, pagine social o domini da rimuovere per estrarre la forma base più pulita.
         */
        private val COMMON_SUFFIX_REGEX = Regex(
            """(?:\s+|_|-)(?:official|italia|italy|it|eu|europe|global|world|club|team|store|shop|online|life|love|prep|style|pics|photos|photography|racing|apparel|bicycles|bikes|bike|cycling|sport|sports|wear|gear|tech)$""",
            RegexOption.IGNORE_CASE
        )

        /**
         * Set di suffissi comuni per la deduplicazione e accorpamento prefissi.
         */
        private val COMMON_SUFFIXES_SET = setOf(
            "official", "italia", "italy", "it", "eu", "europe", "global", "world",
            "club", "team", "store", "shop", "online", "life", "love", "prep", "style",
            "pics", "photos", "photography", "racing", "apparel", "bicycles", "bikes",
            "bike", "cycling", "sport", "sports", "wear", "gear", "tech"
        )

        /**
         * Parole generiche iniziali che non devono fungere da prefisso di brand nell'accorpamento automatico multi-voce.
         */
        private val GENERIC_LEADING_WORDS = setOf(
            "città", "citta", "caffè", "caffe", "scarpe", "viaggi", "cucina", "cinema",
            "musica", "fitness", "gadget", "sviluppo", "fotografia", "intelligenza",
            "specialty", "interior", "ecommerce", "e-commerce", "mountain", "ciclismo",
            "smart", "triathlon", "endurance", "running", "outdoor", "nuova", "nuovo",
            "best", "free", "good", "home", "page", "site", "sito", "blog", "news"
        )
    }

    /**
     * Rappresenta un'istanza grezza estratta dai file JSON prima della normalizzazione e del compattamento globale.
     */
    private data class RawExtractedItem(
        val category: String,
        val rawTopic: String,
        val weight: Int = 1
    )

    /**
     * Accumulatore per il compattamento cross-categoria di un topic/azienda.
     */
    private data class TopicAccumulator(
        var totalScore: Int,
        var bestCategory: String,
        var occurrences: Int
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
     * applicando la normalizzazione semantica e il compattamento cross-categoria per rilevanza.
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
                                entryName.endsWith("locations_of_interest.json") ||
                                        entryName.endsWith("profile_based_in.json") -> {
                                    val isPrimaryLocation = entryName.endsWith("profile_based_in.json")
                                    parseLocations(jsonElement, rawItems, isPrimaryLocation)
                                }
                                else -> {
                                    // Unifica your_topics.json, ads_interests.json, recommended_topics.json
                                    // nella macro-categoria "Interesse (Hashtag)" per evitare frammentazione
                                    val rawFileCat = extractCategory(entry.name)
                                    val topics = mutableListOf<String>()
                                    extractTopics(jsonElement, rawFileCat, topics)
                                    topics.forEach {
                                        rawItems.add(
                                            RawExtractedItem(
                                                category = CATEGORY_HASHTAG,
                                                rawTopic = it,
                                                weight = 3
                                            )
                                        )
                                    }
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

        // --- LAYER DI NORMALIZZAZIONE E COMPATTAMENTO GLOBALE CROSS-CATEGORIA ---
        return processAndDeduplicate(rawItems, now)
    }

    /**
     * Normalizza un topic testuale mappandolo al cluster semantico canonico appropriato
     * o ripulendolo da hashtag, emoji, separatori di titoli web e suffissi ridondanti.
     */
    fun normalizeTopic(rawTopic: String, category: String): String? {
        val fixed = fixMetaEncoding(rawTopic)
        val preCleaned = if (category == CATEGORY_LINK_VISITATO) {
            cleanVisitedLinkTitle(fixed)
        } else {
            fixed
        }
        val cleaned = cleanRawString(preCleaned)
        if (cleaned.length < 2 || cleaned.length > 150) return null
        if (isTechnicalNoise(cleaned)) return null

        val lowerClean = cleaned.lowercase(Locale.ROOT)
        if (lowerClean in GENERIC_HASHTAGS || lowerClean == "perte" || lowerClean == "adv" || lowerClean == "ad") {
            return null
        }

        // Per i luoghi geografici manteniamo il nome pulito della città/zona senza forzare cluster sportivi
        if (category == CATEGORY_LOCATION) {
            val locationWithoutCountry = cleaned.replace(
                Regex("""(?:\s+|,|-)(?:italia|italy)$""", RegexOption.IGNORE_CASE),
                ""
            ).trim()
            val candidate = if (locationWithoutCountry.length >= 2) locationWithoutCountry else cleaned
            return toTitleCase(candidate)
        }

        // Chiave compatta (senza spazi/trattini/apostrofi) per il matching semantico dei cluster
        val key = lowerClean.replace(" ", "").replace("-", "").replace("'", "")

        // 1. Strava
        if (key in setOf("strava", "stravacycling", "stravaclub", "stravarun", "stravaphoto")) {
            return "Strava"
        }

        // 2. Smart Trainer & Ciclismo Indoor (Magene/Elite)
        if (key in setOf(
                "magene", "magenet500", "wearemagenius", "biketrainer", "indoorcycling",
                "smarttrainer", "zwift", "elitecycling", "wahoofitness", "rouvy", "tacx"
            ) ||
            key.startsWith("biketrainer") ||
            key.startsWith("indoorcycling") ||
            key.startsWith("smarttrainer") ||
            key.startsWith("zwift")
        ) {
            return "Smart Trainer & Ciclismo Indoor (Magene/Elite)"
        }

        // 3. Gravel Bike
        if (key in setOf("gravel", "gravelbike", "gravelcycling", "gravelbikes", "avona32", "gravelgrinder") ||
            key.startsWith("gravel")
        ) {
            return "Gravel Bike"
        }

        // 4. Mountain Bike (MTB)
        if (key in setOf("mtb", "mtblife", "mtblove", "mountainbike", "mountainbikes", "amflowbikes", "amflow") ||
            key.startsWith("mtb") ||
            key.startsWith("mountainbik") ||
            key.startsWith("amflow") ||
            key.startsWith("downhillmtb") ||
            key.startsWith("enduromtb")
        ) {
            return "Mountain Bike (MTB)"
        }

        // 5. Ciclismo su Strada
        if (key in setOf(
                "ciclismo", "cycling", "cyclinglife", "cyclingphotos", "cyclingpics",
                "cyclingstyle", "cyclingkit", "cyclingadventure", "cyclingphotography",
                "cyclinglifestyle", "roadcycling", "fromwhereiride", "velo", "vélo",
                "cycle", "cyclist", "bici", "ciclista", "bikelife", "ciclismosustrada",
                "bicidacorsa", "roadbike", "roadbikes", "bikeporn", "bikeride", "bikelovers"
            ) ||
            key.startsWith("cycling") ||
            key.startsWith("ciclismo") ||
            key.startsWith("roadcycling") ||
            key.startsWith("roadbike") ||
            key.startsWith("bicidacorsa") ||
            key.startsWith("fromwhereiride")
        ) {
            return "Ciclismo su Strada"
        }

        // 6. Triathlon & Ironman
        if (key in setOf("ironman", "ironmanprep", "ironmantri", "triathlon", "triathlete", "triathlonlife") ||
            key.startsWith("ironman") ||
            key.startsWith("triathlon") ||
            key.startsWith("triathlet") ||
            key.startsWith("swimbikerun")
        ) {
            return "Triathlon & Ironman"
        }

        // 7. Calcio
        if (key in setOf("calcio", "football", "seriea", "championsleague", "footballclub", "fantacalcio", "soccer") ||
            key.startsWith("championsleague") ||
            key.startsWith("fantacalcio") ||
            key.startsWith("seriea")
        ) {
            return "Calcio"
        }

        // 8. Endurance & Nutrizione Sportiva
        if (key in setOf("endurance", "4e", "4endurance", "beyourbestyou", "nutrizionesportiva", "sportsnutrition") ||
            key.startsWith("4endurance") ||
            key.startsWith("nutrizionesportiva") ||
            key.startsWith("sportsnutrition")
        ) {
            return "Endurance & Nutrizione Sportiva"
        }

        // Pulizia suffissi comuni (es. Decathlon Italia -> Decathlon, Rapha Racing -> Rapha)
        var withoutSuffix = cleaned
        while (true) {
            val next = withoutSuffix.replace(COMMON_SUFFIX_REGEX, "").trim()
            if (next == withoutSuffix || next.length < 2) break
            withoutSuffix = next
        }
        val finalCandidate = if (withoutSuffix.length >= 2) withoutSuffix else cleaned

        return toTitleCase(finalCandidate)
    }

    /**
     * Pulisce il titolo di una pagina web visitata rimuovendo suffissi di dominio o separatori ridondanti
     * (es. "Rapha Pro Team - Official Store | Rapha.cc" -> "Rapha Pro Team").
     */
    private fun cleanVisitedLinkTitle(rawTitle: String): String {
        var title = rawTitle.trim()
        // Rimuove suffissi dopo " | " o " - Sito Ufficiale / Home / Shop"
        val separators = listOf(" | ", " — ", " – ", " - ")
        for (sep in separators) {
            if (title.contains(sep)) {
                val parts = title.split(sep).map { it.trim() }.filter { it.length >= 2 }
                if (parts.isNotEmpty()) {
                    // Sceglie la parte iniziale se informativa, scartando diciture generiche
                    val first = parts.first()
                    if (!first.equals("Home", ignoreCase = true) &&
                        !first.equals("Welcome", ignoreCase = true) &&
                        !first.equals("Shop", ignoreCase = true)
                    ) {
                        title = first
                    } else if (parts.size > 1) {
                        title = parts[1]
                    }
                }
            }
        }
        // Rimuove estensioni dominio comuni (es. .com, .it, .eu)
        title = title.replace(Regex("""\.(com|it|eu|org|net|io|cc|co\.uk)\b""", RegexOption.IGNORE_CASE), "")
        return title.trim()
    }

    /**
     * Compatta e deduplica globalmente i dati estratti:
     * 1. Esclude completamente Ricerche, Post Salvati, Follower, Profili cercati, Preferiti e Suggerimenti.
     * 2. Mantiene i "Luogo di Interesse" in un bucket geografico dedicato per future raccomandazioni di attività in zona.
     * 3. Unifica cross-categoria i topic tra "Link Visitato" (1°), "Interesse (Hashtag)" (2°) e "Brand & Inserzionisti" (3°),
     *    promuovendo ogni voce alla categoria più importante in cui è apparsa e sommando i punteggi pesati.
     */
    private fun processAndDeduplicate(
        rawItems: List<RawExtractedItem>,
        now: Long
    ): List<UserInterestEntity> {
        val globalInterests = mutableMapOf<String, TopicAccumulator>()
        val locationInterests = mutableMapOf<String, Int>()

        for (item in rawItems) {
            val mappedCategory = mapToCanonicalCategory(item.category) ?: continue
            val norm = normalizeTopic(item.rawTopic, mappedCategory) ?: continue

            if (mappedCategory == CATEGORY_LOCATION) {
                locationInterests[norm] = (locationInterests[norm] ?: 0) + item.weight
            } else {
                val existingKey = globalInterests.keys.firstOrNull { it.equals(norm, ignoreCase = true) }
                if (existingKey != null) {
                    val acc = globalInterests[existingKey]!!
                    acc.totalScore += item.weight
                    acc.occurrences += 1
                    if (getCategoryPriority(mappedCategory) < getCategoryPriority(acc.bestCategory)) {
                        acc.bestCategory = mappedCategory
                    }
                } else {
                    globalInterests[norm] = TopicAccumulator(
                        totalScore = item.weight,
                        bestCategory = mappedCategory,
                        occurrences = 1
                    )
                }
            }
        }

        // Fase A: Se 2 o più voci iniziano con la stessa parola-brand (es. "Colnago V4rs" e "Colnago C68"),
        // promuove il prefisso comune come base canonica
        val leadingWordGroups = globalInterests.keys
            .filter { it.contains(" ") }
            .groupBy { it.substringBefore(" ").lowercase(Locale.ROOT) }

        for ((leadingLower, keys) in leadingWordGroups) {
            if (leadingLower.length >= 4 && leadingLower !in GENERIC_LEADING_WORDS) {
                val hasStandaloneBase = globalInterests.keys.any { it.equals(leadingLower, ignoreCase = true) }
                if (keys.size >= 2 && !hasStandaloneBase) {
                    val canonicalBase = toTitleCase(leadingLower)
                    globalInterests[canonicalBase] = TopicAccumulator(
                        totalScore = 0,
                        bestCategory = CATEGORY_BRAND,
                        occurrences = 0
                    )
                }
            }
        }

        // Fase B: Accorpamento globale per prefisso e contenimento (es. "Decathlon" + "Decathlon Italia",
        // "Specialized" in Brand + "Specialized Tarmac" in Link Visitato -> "Specialized" in Link Visitato)
        val sortedGlobalKeys = globalInterests.keys.sortedBy { it.length }
        val mergedGlobal = mutableMapOf<String, TopicAccumulator>()

        for (key in sortedGlobalKeys) {
            val currentAcc = globalInterests[key] ?: continue
            val existingBase = mergedGlobal.keys.firstOrNull { base ->
                isCompactableIntoBase(base, key)
            }

            if (existingBase != null) {
                val baseAcc = mergedGlobal[existingBase]!!
                baseAcc.totalScore += currentAcc.totalScore
                baseAcc.occurrences += currentAcc.occurrences
                if (getCategoryPriority(currentAcc.bestCategory) < getCategoryPriority(baseAcc.bestCategory)) {
                    baseAcc.bestCategory = currentAcc.bestCategory
                }
            } else {
                mergedGlobal[key] = TopicAccumulator(
                    totalScore = currentAcc.totalScore,
                    bestCategory = currentAcc.bestCategory,
                    occurrences = currentAcc.occurrences
                )
            }
        }

        // Fase C: Deduplicazione per prefisso nel bucket geografico "Luogo di Interesse"
        val sortedLocations = locationInterests.keys.sortedBy { it.length }
        val mergedLocations = mutableMapOf<String, Int>()
        for (locKey in sortedLocations) {
            val score = locationInterests[locKey] ?: 0
            val existingLocBase = mergedLocations.keys.firstOrNull { base ->
                base.equals(locKey, ignoreCase = true) ||
                        (base.length >= 3 && locKey.length > base.length &&
                                locKey.startsWith(base, ignoreCase = true) &&
                                (locKey[base.length] == ' ' || locKey[base.length] == ',' || locKey[base.length] == '-'))
            }
            if (existingLocBase != null) {
                mergedLocations[existingLocBase] = (mergedLocations[existingLocBase] ?: 0) + score
            } else {
                mergedLocations[locKey] = score
            }
        }

        // Fase D: Costruzione delle entità finali con limiti di compattamento (Cap) per categoria
        val finalEntities = mutableListOf<UserInterestEntity>()

        val groupedByBestCat = mergedGlobal.entries.groupBy { it.value.bestCategory }
        for ((category, entries) in groupedByBestCat) {
            val sortedEntries = entries.sortedWith(
                compareByDescending<Map.Entry<String, TopicAccumulator>> { it.value.totalScore }
                    .thenByDescending { it.value.occurrences }
                    .thenBy { it.key }
            )

            val cappedEntries = when (category) {
                CATEGORY_LINK_VISITATO -> sortedEntries.take(15)
                CATEGORY_HASHTAG -> sortedEntries.take(20)
                CATEGORY_BRAND -> sortedEntries.take(15)
                else -> sortedEntries.take(15)
            }

            for (entry in cappedEntries) {
                finalEntities.add(
                    UserInterestEntity(
                        category = category,
                        topic = entry.key,
                        extractedAt = now + (entry.value.totalScore * 1000L)
                    )
                )
            }
        }

        // Aggiunge i Luoghi di Interesse (ordinati a partire dalla città principale del profilo, max 10)
        val topLocations = mergedLocations.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(10)

        for (locEntry in topLocations) {
            finalEntities.add(
                UserInterestEntity(
                    category = CATEGORY_LOCATION,
                    topic = locEntry.key,
                    extractedAt = now + (locEntry.value * 1000L)
                )
            )
        }

        // Ordina prioritariamente per importanza della categoria (1° Link Visitato, 2° Hashtag, 3° Brand, 4° Luoghi)
        // e secondariamente per punteggio di rilevanza decrescente
        return finalEntities.sortedWith(
            compareBy<UserInterestEntity> { getCategoryPriority(it.category) }
                .thenByDescending { it.extractedAt }
                .thenBy { it.topic }
        )
    }

    /**
     * Verifica se la chiave più lunga [candidate] può essere accorpata nella forma base più corta [base].
     */
    private fun isCompactableIntoBase(base: String, candidate: String): Boolean {
        if (base.equals(candidate, ignoreCase = true)) return true
        if (base.length < 3 || candidate.length <= base.length) return false

        // 1. Matching per prefisso (es. "Decathlon" <- "Decathlon Italia", "Magene" <- "MageneT500")
        if (candidate.startsWith(base, ignoreCase = true)) {
            val boundaryChar = candidate[base.length]
            val remainder = candidate.substring(base.length).trim().lowercase(Locale.ROOT)
            if (remainder.isEmpty() ||
                boundaryChar == ' ' ||
                boundaryChar == '_' ||
                boundaryChar == '-' ||
                remainder.all { it.isDigit() } ||
                remainder in COMMON_SUFFIXES_SET ||
                (remainder.startsWith("t") && remainder.substring(1).all { it.isDigit() })
            ) {
                return true
            }
        }

        // 2. Matching per parola intera contenuta (es. base="Specialized" dentro "Nuova Specialized Tarmac")
        if (base.length >= 4 && !base.contains(" ")) {
            val words = candidate.split(" ", "-", "_")
            if (words.any { it.equals(base, ignoreCase = true) }) {
                return true
            }
        }

        return false
    }

    /**
     * Mappa una categoria grezza alla macro-categoria canonica compattata,
     * oppure restituisce null se la categoria deve essere esclusa (es. Ricerca, Post Salvato, Follow).
     */
    private fun mapToCanonicalCategory(rawCategory: String): String? {
        val lower = rawCategory.lowercase(Locale.ROOT).trim()
        if (lower == "ricerca" ||
            lower == "post salvato" ||
            lower == "saved_posts" ||
            lower == "word_or_phrase_searches" ||
            lower == "account seguito" ||
            lower == "profilo cercato" ||
            lower.contains("search") ||
            lower.contains("saved") ||
            lower.contains("follow") ||
            lower.contains("favorit") ||
            lower.contains("not_interest") ||
            lower.contains("hide_stor") ||
            lower.contains("suggest")
        ) {
            return null
        }

        return when {
            rawCategory == CATEGORY_LINK_VISITATO || lower.contains("link") -> CATEGORY_LINK_VISITATO
            rawCategory == CATEGORY_LOCATION || lower.contains("luogo") || lower.contains("location") -> CATEGORY_LOCATION
            rawCategory == CATEGORY_BRAND ||
                    rawCategory == "Brand Affine" ||
                    rawCategory == "Brand Visualizzato" ||
                    lower.contains("brand") ||
                    lower.contains("advertiser") -> CATEGORY_BRAND
            else -> CATEGORY_HASHTAG
        }
    }

    /**
     * Gerarchia di priorità delle categorie valutata per il benessere digitale:
     * 1° Aziende e Siti Visitati (intenzione attiva dell'utente)
     * 2° Interesse (Hashtag) & Topic tematici (affinità di contenuto)
     * 3° Brand & Inserzionisti (aziende che hanno fatto pubblicità sul profilo)
     * 99° Luogo di Interesse (conservati per consigliare attività vicine alla zona dell'utente)
     */
    private fun getCategoryPriority(category: String): Int = when (category) {
        CATEGORY_LINK_VISITATO -> 1
        CATEGORY_HASHTAG -> 2
        CATEGORY_BRAND, "Brand Affine", "Brand Visualizzato" -> 3
        CATEGORY_LOCATION -> 99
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
     * Esclude esplicitamente Ricerche, Post Salvati, Account seguiti, Follower, Follow request,
     * Profili cercati, Profili preferiti, Post non di interesse, Storie nascoste e Suggerimenti rimossi.
     */
    private fun isRelevantEntry(entry: ZipEntry): Boolean {
        if (entry.isDirectory) return false
        val name = entry.name.lowercase(Locale.ROOT)
        if (!name.endsWith(".json")) return false
        if (name.contains("other_categories_used_to_reach_you")) return false

        // Esclude account seguiti, follower, richieste di follow e cartelle correlate
        if (name.contains("follow") ||
            name.contains("follower") ||
            name.contains("following") ||
            name.contains("followers_and_following")
        ) {
            return false
        }

        // Esclude tutte le ricerche (sia ricerche parole/frasi sia profili cercati)
        if (name.contains("word_or_phrase_searches") ||
            name.contains("recent_searches") ||
            name.contains("profile_searches") ||
            name.contains("searches_user")
        ) {
            return false
        }

        // Esclude post salvati
        if (name.contains("saved_posts") ||
            name.contains("/saved/") ||
            name.startsWith("saved/")
        ) {
            return false
        }

        // Esclude profili preferiti (profiles you have favorited)
        if (name.contains("favorit")) {
            return false
        }

        // Esclude post contrassegnati come non di interesse (posts you are not interested in)
        if (name.contains("not_interest") || name.contains("not_interested")) {
            return false
        }

        // Esclude storie nascoste (hide story from / hide stories from)
        if (name.contains("hide_stor") || name.contains("hidden_stor")) {
            return false
        }

        // Esclude suggerimenti rimossi o ignorati (removed suggestions / dismissed suggestions)
        if (name.contains("removed_sug") ||
            name.contains("dismissed_sug") ||
            name.contains("suggest")
        ) {
            return false
        }

        return name.contains("link_history") ||
                name.contains("ads_viewed") ||
                (name.contains("posts_you") && !name.contains("not_interest")) ||
                name.contains("advertisers_using_your_activity") ||
                name.contains("locations_of_interest") ||
                name.contains("profile_based_in") ||
                RELEVANT_KEYWORDS.any { name.contains(it) }
    }

    /**
     * 1. Cronologia link e siti aziendali visitati: array con label_values -> "Titolo della pagina del sito web che hai visitato".
     * Peso elevato (5 pt) in quanto rappresenta un'azione intenzionale attiva dell'utente.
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
                        results.add(
                            RawExtractedItem(
                                category = CATEGORY_LINK_VISITATO,
                                rawTopic = rawValue,
                                weight = 5
                            )
                        )
                    }
                }
            }
        }
    }

    /**
     * 2. Inserzioni e post visualizzati: label_values -> blocco "Hashtag" (2° priorità, peso 3)
     * e blocco "Titolare" (3° priorità unificata in Brand & Inserzionisti, peso 2).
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
                        results.add(
                            RawExtractedItem(
                                category = CATEGORY_HASHTAG,
                                rawTopic = rawName,
                                weight = 3
                            )
                        )
                    }
                } else if (title.equals("Titolare", ignoreCase = true)) {
                    val names = extractNamesFromDict(blockObj)
                    for (rawName in names) {
                        val fixed = fixMetaEncoding(rawName).trim()
                        if (AGENCY_EXCLUSION_REGEX.containsMatchIn(fixed)) continue
                        results.add(
                            RawExtractedItem(
                                category = CATEGORY_BRAND,
                                rawTopic = rawName,
                                weight = 2
                            )
                        )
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
     * 3. Aziende che hanno già fatto pubblicità sul profilo (advertisers_using_your_activity_or_information.json):
     * accorpate nella categoria unica "Brand & Inserzionisti" con peso maggiore (2 pt) per i brand affini
     * e peso base (1 pt) per gli altri inserzionisti puliti.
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
            // Esclude agenzie di marketing e sigle societarie generiche
            if (AGENCY_EXCLUSION_REGEX.containsMatchIn(fixed)) continue
            // Esclude caratteri non latini
            if (fixed.any { it.code > 591 }) continue

            if (BRAND_AFFINE_REGEX.containsMatchIn(fixed)) {
                affinityBrands.add(fixed)
            } else {
                cleanBrands.add(fixed)
            }
        }

        // Priorità ai brand affini (peso 2); completa con brand puliti (peso 1)
        val distinctAffinity = affinityBrands.distinctBy { it.lowercase(Locale.ROOT) }
        val distinctClean = cleanBrands
            .filter { clean -> distinctAffinity.none { it.equals(clean, ignoreCase = true) } }
            .distinctBy { it.lowercase(Locale.ROOT) }

        distinctAffinity.take(20).forEach {
            results.add(RawExtractedItem(CATEGORY_BRAND, it, weight = 2))
        }
        distinctClean.take(15).forEach {
            results.add(RawExtractedItem(CATEGORY_BRAND, it, weight = 1))
        }
    }

    /**
     * 4. Luoghi e zona geografica dell'utente (locations_of_interest.json e profile_based_in.json).
     * Conservati per consigliare in futuro attività vicine alla zona dell'utente.
     * La posizione base del profilo (profile_based_in) riceve peso 5 per comparire al primo posto tra i luoghi.
     */
    private fun parseLocations(
        root: JsonElement,
        results: MutableList<RawExtractedItem>,
        isPrimaryLocation: Boolean = false
    ) {
        val extracted = mutableListOf<String>()
        extractTopics(root, "locations", extracted)
        val weight = if (isPrimaryLocation) 5 else 2
        extracted.forEach {
            results.add(
                RawExtractedItem(
                    category = CATEGORY_LOCATION,
                    rawTopic = it,
                    weight = weight
                )
            )
        }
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

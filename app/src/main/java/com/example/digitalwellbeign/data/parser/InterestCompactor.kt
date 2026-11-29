package com.example.digitalwellbeign.data.parser

import com.example.digitalwellbeign.data.local.UserInterestEntity
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.text.Normalizer
import java.util.Locale

/**
 * Rappresenta un elemento grezzo estratto da uno dei file JSON dell'archivio GDPR di Instagram.
 *
 * @param isExplicitMetaTopic true se l'elemento proviene da liste esplicite di topic Meta
 *        (`your_topics.json`, `ads_interests.json`, `recommended_topics.json`).
 */
data class RawInterestItem(
    val category: String,
    val rawTopic: String,
    val weightOverride: Int? = null,
    val isExplicitMetaTopic: Boolean = false,
    val timestampSec: Long? = null
)

/**
 * Rappresenta la co-occorrenza all'interno dello stesso post/inserzione (`ads_viewed.json`,
 * `posts_you're_interested_or_not_interested_in.json`, `saved_posts.json`, `liked_posts.json`)
 * tra i titolari/brand (`owners`), gli hashtag tematici (`hashtags`) e il `timestampSec` del post.
 */
data class PostCoOccurrence(
    val owners: List<String>,
    val hashtags: List<String>,
    val timestampSec: Long? = null
)

/**
 * Motore agnostico al dominio (100% locale, zero dizionari/ML) per l'estrazione dei
 * **Macro-Interessi** dell'utente dall'archivio GDPR di Instagram:
 * 1. Separazione strutturale tra fonti Topic-Native (candidati macro-interessi) e fonti
 *    Entity-Native (brand, siti visitati, creator usati come combustibile di scoring).
 * 2. Self-Brand Filter: soppressione automatica di hashtag/satelliti di brand usati da <= 1 titolare.
 * 3. Grafo di co-occorrenza (Author Diversity Bonus + Propagazione Brand -> Macro-Interesse)
 *    e Cross-Entity Token Voting su nomi composti e titoli visitati.
 * 4. Compattamento algoritmico (stripping suffissi social, prefisso sicuro, suffisso composto
 *    e Jaro-Winkler >= 0.90) con taglio Top-15 Macro-Interessi + Top-5 Luoghi di Interesse.
 */
class InterestCompactor {

    companion object {
        const val CATEGORY_MACRO_INTEREST = "Macro-Interesse"
        const val CATEGORY_SAVED_COLLECTION = "Collezione Salvata"
        const val CATEGORY_SAVED_HASHTAG = "Hashtag Salvato"
        const val CATEGORY_INTERESTED_HASHTAG = "Hashtag Interesse"
        const val CATEGORY_LIKED_HASHTAG = "Hashtag Piaciuto"
        const val CATEGORY_RICERCA = "Ricerca"
        const val CATEGORY_PROFILO_CERCATO = "Profilo Cercato"
        const val CATEGORY_POST_SALVATO = "Post Salvato"
        const val CATEGORY_LINK_VISITATO = "Link Visitato"
        const val CATEGORY_HASHTAG = "Interesse (Hashtag)"
        const val CATEGORY_BRAND_VISUALIZZATO = "Brand Visualizzato"
        const val CATEGORY_BRAND_AFFINE = "Brand Affine"
        const val CATEGORY_ACCOUNT_SEGUITO = "Account Seguito"
        const val CATEGORY_LIKED_CREATOR = "Creator Piaciuto"
        const val CATEGORY_BRAND = "Brand & Inserzionisti"
        const val CATEGORY_LOCATION = "Luogo di Interesse"
        const val CATEGORY_SECONDARY_LOCATION = "Luogo Secondario"

        const val MAX_MACRO_INTERESTS = 15
        const val MAX_PRIMARY_LOCATIONS = 1
        const val MAX_LOCATIONS = 5
        const val CROSS_SOURCE_BONUS_PER_EXTRA_CATEGORY = 3
        const val ACTIVE_OWNER_DIVERSITY_BONUS = 6
        const val MAX_ACTIVE_OWNER_DIVERSITY_BONUS = 54
        const val PASSIVE_OWNER_DIVERSITY_BONUS = 1
        const val MAX_PASSIVE_OWNER_DIVERSITY_BONUS = 4
        const val MAX_PASSIVE_AD_BASE_SCORE = 6
        const val MAX_PROPAGATED_SCORE_PER_BRAND = 10
        const val MAX_TOTAL_PROPAGATED_BRAND_SCORE = 60
        const val TEMPORAL_BONUS_PER_EXTRA_MONTH = 12
        const val MAX_TEMPORAL_CONSISTENCY_BONUS = 60
        const val MAX_SEMANTIC_HUB_BONUS = 30
        const val REDUNDANT_COTAG_MIN_POSTS = 4
        const val REDUNDANT_COTAG_THRESHOLD = 0.60
        const val TOKEN_VOTE_WEIGHT = 3
        const val MAX_TOKEN_VOTE_BONUS = 18

        /**
         * 1a. Blacklist Universale: stop-word social, formati Reels/Edit generici, termini promozionali/stagionali
         * e mega-piattaforme retail/social usate trasversalmente su Instagram.
         */
        private val UNIVERSAL_STOPWORDS = setOf(
            "fyp", "perte", "foryou", "foryoupage", "viral", "trending", "reels", "reel",
            "adv", "ad", "ads", "sponsored", "sponsorizzato", "supplied", "gifted",
            "pubblicita", "pubblicità", "advertising", "marketing",
            "instagood", "instadaily", "instalike", "instamood", "insta", "ig",
            "photooftheday", "picoftheday", "bestoftheday", "explore", "explorepage", "esplora",
            "follow", "followme", "followforfollow", "f4f", "like", "likes", "likeforlikes", "like4like",
            "instagram", "facebook", "tiktok", "youtube", "whatsapp", "google", "meta", "pinterest",
            "linkedin", "twitter", "snapchat", "amazon", "ebay", "shein", "temu", "aliexpress", "zalando",
            "reelsinstagram", "reelitfeelit", "reelsvideo", "viralvideos", "viralpost",
            "video", "videos", "post", "posts", "new", "newpost", "love", "life", "daily",
            "official", "italia", "italy", "world", "media", "shop", "store", "online",
            "promo", "promozione", "promozioni", "offer", "offers", "offerta", "offerte",
            "sale", "sales", "saldi", "sconto", "sconti", "discount", "discounts", "coupon",
            "deal", "deals", "outlet", "blackfriday", "cybermonday", "calendarioavvento", "avvento",
            "giveaway", "contest", "regalo", "regali", "gift", "gifts", "natale", "christmas", "xmas",
            "spedizione", "shipping", "delivery", "madeinitaly", "novita", "novità",
            "limited", "exclusive", "premium", "quality", "custom",
            "news", "blog", "tips", "best", "top", "free", "link", "bio", "linkinbio",
            "trend", "happy", "smile", "me", "cute", "tbt", "repost", "bhfyp", "ootd",
            "edit", "edits", "funny", "relatable", "omgpage", "omgpageedit", "pov", "mood",
            "aesthetic", "storytime", "besties", "bestiesforever", "couple", "couples",
            "girls", "boys", "women", "men", "married", "goals", "lifestyle", "vibes",
            "grwm", "fyppage", "fypシ", "friends", "family", "quotes", "quote",
            "home", "homepage", "welcome", "accedi", "login", "page", "site", "sito", "web", "app", "channel"
        )

        /**
         * Località geografiche comuni (regioni, capoluoghi italiani e principali metropoli internazionali)
         * escluse SOLO dai Macro-Interessi (e NON da `Luogo di Interesse`), per evitare che hashtag
         * geo-targettizzati compaiano come hobby anche quando mancano da `locations_of_interest.json`.
         */
        private val GEOGRAPHIC_STOPWORDS = setOf(
            // Regioni e aree italiane
            "emilia", "romagna", "emiliaromagna", "lombardia", "lazio", "campania", "sicilia",
            "veneto", "piemonte", "puglia", "toscana", "calabria", "sardegna", "liguria",
            "marche", "abruzzo", "friuli", "trentino", "altoadige", "umbria", "basilicata",
            "molise", "valledaosta", "salento", "brianza", "versilia", "riviera", "adriatico",
            // Capoluoghi e principali città italiane
            "roma", "rome", "milano", "milan", "napoli", "naples", "torino", "turin",
            "palermo", "genova", "genoa", "bologna", "firenze", "florence", "bari",
            "catania", "venezia", "venice", "verona", "messina", "padova", "trieste",
            "brescia", "parma", "taranto", "prato", "modena", "reggio", "reggioemilia",
            "reggiocalabria", "perugia", "ravenna", "livorno", "cagliari", "foggia",
            "rimini", "salerno", "ferrara", "sassari", "latina", "giugliano", "monza",
            "siracusa", "pescara", "bergamo", "forli", "forlicesena", "cesena", "trento",
            "vicenza", "terni", "bolzano", "novara", "piacenza", "ancona", "andria",
            "arezzo", "udine", "lecce", "pesaro", "alessandria", "barletta", "catanzaro",
            "pistoia", "brindisi", "pisa", "como", "lucca", "treviso", "varese", "grosseto",
            "caserta", "asti", "ragusa", "cremona", "pavia", "massa", "trapani", "cosenza",
            "potenza", "viterbo", "savona", "benevento", "crotone", "matera", "siena",
            "mantova", "avellino", "teramo", "agrigento", "cuneo", "frosinone", "chieti",
            "campobasso", "imperia", "rovigo", "pordenone", "gorizia", "belluno", "sondrio",
            "aosta", "vercelli", "biella", "lodi", "lecco", "verbania", "rieti", "isernia",
            "oristano", "nuoro", "olbia", "alghero", "riccione", "cattolica", "cervia",
            "cesenatico", "imola", "faenza", "carpi", "sassuolo", "sanmarino", "mestre",
            "casalecchio", "fano", "senigallia", "viareggio", "sanremo", "amalfi", "capri",
            // Grandi metropoli / paesi esteri usati spesso negli hashtag geo-targettizzati
            "europa", "europe", "london", "londra", "paris", "parigi", "madrid", "barcelona",
            "barcellona", "berlin", "berlino", "munich", "monaco", "vienna", "zurich", "zurigo",
            "amsterdam", "brussels", "lisbon", "lisbona", "dublin", "dublino", "prague", "praga",
            "athens", "atene", "newyork", "nyc", "miami", "losangeles", "chicago", "sanfrancisco",
            "dubai", "tokyo", "seoul", "singapore", "sydney", "toronto", "france", "francia",
            "spain", "spagna", "germany", "germania", "switzerland", "svizzera", "austria",
            "england", "uk", "usa", "america", "california"
        )

        /**
         * Preposizioni, articoli e congiunzioni neutre (escluso "ai" per preservare l'acronimo AI).
         */
        private val NEUTRAL_CONNECTORS = setOf(
            "in", "di", "a", "da", "e", "ed", "o", "su", "per", "con", "tra", "fra",
            "del", "dello", "della", "dei", "degli", "delle", "al", "allo", "alla", "agli", "alle",
            "nel", "nello", "nella", "nei", "negli", "nelle", "sul", "sulla", "sui", "sulle",
            "il", "lo", "la", "i", "gli", "le", "un", "uno", "una", "come", "fare", "tutto", "tutti",
            "the", "of", "on", "at", "to", "for", "and", "or", "by", "with", "from", "my", "your", "our", "how"
        )

        /**
         * 1b. Rumore tecnico e stringhe di sistema di Meta/Instagram.
         */
        private val TECHNICAL_NOISE_PHRASES = listOf(
            "facebook access",
            "wi-fi",
            "wifi",
            "dispositivo mobile",
            "mobile device",
            "impostazioni",
            "centro assistenza",
            "help center",
            "privacy policy",
            "terms of service",
            "termini di servizio",
            "accesso a facebook",
            "accesso al dispositivo",
            "account center",
            "centro gestione account",
            "other_categories_used_to_reach_you"
        )

        private val TECHNICAL_NOISE_TOKENS_REGEX = Regex(
            """\b(android|ios)\b""",
            RegexOption.IGNORE_CASE
        )

        private val METADATA_KEYS = setOf(
            "topic", "interest", "interests", "interessi", "name", "value",
            "label", "title", "string_map_data", "label_values", "string_list_data",
            "true", "false", "null", "none", "undefined"
        )

        /**
         * 1c. Suffissi societari e di marketing per la pulizia di inserzionisti e brand.
         */
        private val DOTTED_CORPORATE_REGEX = Regex(
            """\b(?:s\.r\.l\.?s?\.?|s\.p\.a\.?|b\.v\.?|s\.a\.s\.?|s\.n\.c\.?|s\.a\.?|co\.|inc\.|ltd\.|corp\.|plc\.|gmbh)\b""",
            RegexOption.IGNORE_CASE
        )

        private val LEGAL_ENTITY_SUFFIXES = setOf(
            "srl", "srls", "spa", "llc", "gmbh", "ltd", "inc", "plc", "bv", "sas", "snc", "ag", "bm", "corp", "co", "sa"
        )

        private val CORPORATE_MARKETING_SUFFIXES = setOf(
            "srl", "srls", "spa", "llc", "gmbh", "ltd", "inc", "plc", "bv", "sas", "snc", "ag", "bm", "corp", "co", "sa",
            "agency", "digital", "marketing", "holdings", "holding", "group", "consulting",
            "solutions", "communications", "communication", "advertising", "adtech", "enterprises",
            "services", "management", "partners", "ventures", "bicycles"
        )

        private val GENERIC_CORPORATE_ONLY_WORDS = CORPORATE_MARKETING_SUFFIXES + UNIVERSAL_STOPWORDS + setOf(
            "global", "international", "enterprise", "service", "system", "systems",
            "network", "networks", "company", "business", "corporate", "brand", "brands",
            "industria", "industrie", "commerciale", "distribuzione", "europe", "eu",
            "partner", "studio", "associati", "team", "center", "centro", "italiana"
        )

        /**
         * Segmenti generici da scartare nei titoli di link_history.json.
         */
        private val GENERIC_LINK_SEGMENTS = setOf(
            "home", "homepage", "pagina iniziale", "welcome", "benvenuto", "benvenuti",
            "link in bio", "linkinbio", "linktree", "accedi", "login", "log in", "sign in",
            "sign up", "registrati", "registrazione", "shop", "store", "online shop",
            "official store", "official site", "sito ufficiale", "official", "checkout",
            "carrello", "cart", "blog", "news", "wiki", "forum", "search", "cerca",
            "recensione", "recensioni", "review", "reviews", "guida", "guide", "tutorial",
            "catalogo", "prodotti", "products", "offerte", "chi siamo", "about", "about us",
            "contatti", "contact", "faq", "supporto", "support", "build", "perfetta", "perfetto"
        )

        /**
         * 2. Suffissi social universali da rimuovere (ordinati dal più lungo al più corto).
         */
        private val SOCIAL_SUFFIXES = listOf(
            "recommendations", "recommendation", "photography", "ishthings", "lifestyle",
            "community", "stagram", "official", "readers", "lovers", "addict", "photos",
            "italia", "italy", "world", "lover", "daily", "style", "vibes", "grams",
            "edits", "gram", "life", "love", "pics", "club", "prep", "tips", "fans",
            "recs", "edit", "tok", "fan", "hub", "lab", "pro", "tv", "it", "uk", "us"
        )

        /**
         * Suffissi generici esclusi dal Token Voting trasversale perché descrivono formati social
         * e non veri macro-interessi.
         */
        private val NON_TOPIC_VOTING_TOKENS = setOf(
            "official", "italia", "italy", "world", "daily", "lovers", "lover", "addict",
            "community", "lifestyle", "stagram", "vibes", "grams", "gram", "life", "love",
            "pics", "photos", "club", "prep", "tips", "fans", "fan", "hub", "lab", "pro",
            "style", "store", "shop", "online", "team", "channel", "page", "site", "web", "app"
        )

        private val THREE_LETTER_ROOT_ALLOWED_SUFFIXES = setOf(
            "photography", "lifestyle", "community", "stagram", "official",
            "lovers", "addict", "photos", "italia", "italy", "world",
            "lover", "daily", "vibes", "grams", "gram",
            "life", "love", "pics", "club", "prep", "tips", "fans"
        )

        private val EXCLUDED_THREE_LETTER_ROOTS = setOf(
            "pro", "for", "out", "con", "per", "pre", "sub", "epi", "dia", "ana",
            "the", "and", "all", "new", "old", "big", "top", "hot", "low", "bad", "one", "two"
        )

        private val EXCLUDED_GRAM_ROOTS = setOf(
            "tele", "ana", "dia", "epi", "holo", "kilo", "mono", "para", "poly", "cardio", "histo", "sono", "chrono"
        )

        private val PROTECTED_IT_ENDINGS = listOf(
            "fit", "bit", "dit", "mit", "rit", "pit", "nit", "uit", "xit", "lit", "sit", "vit", "kit", "hit"
        )

        private val SPACE_SEPARATED_EXTRA_SUFFIXES = setOf(
            "store", "shop", "online", "bicycles", "racing", "team", "channel", "page", "site", "web", "app"
        )

        private val KNOWN_SHORT_ACRONYMS = setOf(
            "mtb", "ai", "diy", "pc", "tv", "vr", "ar", "dj", "ui", "ux",
            "rpg", "fps", "mmorpg", "bmx", "fpv", "ps5", "ps4", "f1", "gt3", "3d", "gpu", "cpu", "ssd", "nft"
        )

        private val VOWELS = setOf('a', 'e', 'i', 'o', 'u', 'y', 'à', 'è', 'é', 'ì', 'ò', 'ù')

        private const val MULTI_MONTH_MIN_SPAN_SEC = 60L * 86_400L

        private val ACTIVE_TOPIC_CATEGORIES = setOf(
            CATEGORY_SAVED_HASHTAG,
            CATEGORY_INTERESTED_HASHTAG,
            CATEGORY_LIKED_HASHTAG,
            CATEGORY_RICERCA
        )

        // Precompiled Regex constants hoisted out of hot loops
        private val LINK_SEPARATOR_REGEX = Regex("""\s*(?:\||—|–|•|·|»|«)\s*|\s+[-:/]\s+""")
        private val WWW_PREFIX_REGEX = Regex("""^www\.""", RegexOption.IGNORE_CASE)
        private val TLD_SUFFIX_REGEX = Regex(
            """\.(com|it|eu|org|net|io|cc|co\.uk|tv|gg|shop|store|info|biz)\b.*$""",
            RegexOption.IGNORE_CASE
        )
        private val COUNTRY_SUFFIX_REGEX = Regex("""(?:\s+|-)(?:italia|italy)$""", RegexOption.IGNORE_CASE)
        private val WHITESPACE_REGEX = Regex("""\s+""")
        private val EMAIL_REGEX = Regex("""[a-z0-9._%+-]+@[a-z0-9.-]+\.[a-z]{2,}""")
        private val NON_ALNUM_SPACE_REGEX = Regex("""[^A-Za-z0-9 ]""")
        private val COMBINING_DIACRITICAL_REGEX = Regex("""\p{InCombiningDiacriticalMarks}+""")
        private val NON_LOWER_ALNUM_SPACE_REGEX = Regex("""[^a-z0-9 ]""")
    }

    private data class CleanedCandidate(
        val clusterKey: String,
        val collapsedKey: String,
        val displayTopic: String,
        val category: String,
        val weight: Int,
        val hasAccents: Boolean,
        val hasSpaces: Boolean,
        val uppercaseAcronyms: Set<String>,
        val isExplicitMetaTopic: Boolean
    )

    private class EntityAccumulator(
        var clusterKey: String,
        var collapsedKey: String,
        var displayTopic: String,
        var baseScore: Int,
        var activeScore: Int,
        var occurrences: Int,
        val distinctCategories: MutableSet<String> = mutableSetOf(),
        val distinctActiveCategories: MutableSet<String> = mutableSetOf(),
        val uppercaseAcronyms: MutableSet<String> = mutableSetOf()
    ) {
        val affinityScore: Int
            get() = baseScore + ((distinctCategories.size - 1).coerceAtLeast(0) * CROSS_SOURCE_BONUS_PER_EXTRA_CATEGORY)

        /**
         * Affinità derivata ESCLUSIVAMENTE da azioni attive dell'utente (Link Visitato, Profilo Cercato,
         * Post Salvato, Account Seguito, Ricerca diretta del brand). Vale 0 per inserzionisti 100% passivi.
         */
        val activeAffinityScore: Int
            get() = if (activeScore <= 0) 0 else activeScore +
                    ((distinctActiveCategories.size - 1).coerceAtLeast(0) * CROSS_SOURCE_BONUS_PER_EXTRA_CATEGORY)
    }

    private class MacroClusterAccumulator(
        var clusterKey: String,
        var collapsedKey: String,
        var displayTopic: String,
        var baseScore: Int,
        var occurrences: Int,
        var hasAccents: Boolean,
        var hasSpaces: Boolean,
        var isExplicitMetaTopic: Boolean,
        val distinctTopicCategories: MutableSet<String> = mutableSetOf(),
        val distinctOwners: MutableSet<String> = mutableSetOf(),
        val activeOwners: MutableSet<String> = mutableSetOf(),
        val distinctMonths: MutableSet<Int> = mutableSetOf(),
        val mergedKeys: MutableSet<String> = mutableSetOf(),
        val uppercaseAcronyms: MutableSet<String> = mutableSetOf(),
        var authorDiversityBonus: Int = 0,
        var propagatedBrandScore: Int = 0,
        var temporalConsistencyBonus: Int = 0,
        var semanticHubBonus: Int = 0,
        var tokenVotingBonus: Int = 0
    ) {
        val crossSourceBonus: Int
            get() = ((distinctTopicCategories.size - 1).coerceAtLeast(0) * CROSS_SOURCE_BONUS_PER_EXTRA_CATEGORY)

        val totalScore: Int
            get() = baseScore + crossSourceBonus + authorDiversityBonus + propagatedBrandScore +
                    temporalConsistencyBonus + semanticHubBonus + tokenVotingBonus
    }

    /**
     * Esegue la pipeline a 4 fasi per estrarre i **Top-15 Macro-Interessi** (sopprimendo brand e
     * satelliti ma propagando il loro punteggio verso i temi co-occorrenti) e i **Top-5 Luoghi di Interesse**,
     * assegnando `extractedAt` strettamente decrescente (`baseTimestamp - index`).
     */
    fun compactAndRank(
        rawItems: List<RawInterestItem>,
        baseTimestamp: Long = System.currentTimeMillis(),
        coOccurrences: List<PostCoOccurrence> = emptyList(),
        rawLinkTitles: List<String> = emptyList()
    ): List<UserInterestEntity> {
        val entityBuckets = mutableMapOf<String, EntityAccumulator>()
        val entityCollapsedIndex = mutableMapOf<String, String>()
        val topicBuckets = mutableMapOf<String, MacroClusterAccumulator>()
        val topicCollapsedIndex = mutableMapOf<String, String>()
        val locationBuckets = mutableMapOf<String, MacroClusterAccumulator>()
        val secondaryLocationBuckets = mutableMapOf<String, MacroClusterAccumulator>()
        val categoryMinTs = mutableMapOf<String, Long>()
        val categoryMaxTs = mutableMapOf<String, Long>()
        var globalMinTs = Long.MAX_VALUE
        var globalMaxTs = Long.MIN_VALUE

        // Raccoglie testi grezzi di entità ad alta intenzionalità e chiavi geografiche secondarie (es. regioni)
        val entityRawTexts = mutableListOf<Pair<String, String>>() // Pair(entityOwnerKey, rawText)
        val extraLocationKeys = mutableSetOf<String>()

        // --- FASE 1: SEPARAZIONE STRUTTURALE (TOPIC-NATIVE vs ENTITY-NATIVE vs LUOGHI) ---
        for (raw in rawItems) {
            val canonicalCat = resolveCanonicalCategory(raw.category) ?: continue

            when {
                canonicalCat == CATEGORY_LOCATION || canonicalCat == CATEGORY_SECONDARY_LOCATION -> {
                    // Estrae eventuali segmenti geografici secondari (es. "Bologna, Emilia-Romagna, Italy" -> "bologna", "emilia romagna")
                    extractAllLocationKeys(raw.rawTopic).forEach { extraLocationKeys.add(it) }

                    val locDisplay = normalizeLocation(raw.rawTopic) ?: continue
                    val locKey = toAccentFreeKey(locDisplay)
                    if (locKey.length < 3) continue
                    val weight = raw.weightOverride ?: 2
                    val targetBuckets = if (canonicalCat == CATEGORY_LOCATION) {
                        locationBuckets
                    } else {
                        secondaryLocationBuckets
                    }
                    val existing = targetBuckets[locKey]
                    if (existing != null) {
                        existing.baseScore += weight
                        existing.occurrences += 1
                        if (!existing.hasAccents && locDisplay.any { it.code > 127 }) {
                            existing.displayTopic = locDisplay
                            existing.hasAccents = true
                        }
                    } else {
                        targetBuckets[locKey] = MacroClusterAccumulator(
                            clusterKey = locKey,
                            collapsedKey = locKey.replace(" ", ""),
                            displayTopic = locDisplay,
                            baseScore = weight,
                            occurrences = 1,
                            hasAccents = locDisplay.any { it.code > 127 },
                            hasSpaces = locDisplay.contains(" "),
                            isExplicitMetaTopic = false
                        )
                    }
                }

                isEntityNativeCategory(canonicalCat) -> {
                    val candidate = extractCandidate(raw.rawTopic, canonicalCat, raw.weightOverride, false) ?: continue
                    val isActiveSignal = isHighIntentEntityCategory(canonicalCat)
                    val activeWeight = if (isActiveSignal) {
                        when (canonicalCat) {
                            CATEGORY_ACCOUNT_SEGUITO -> 3
                            CATEGORY_LIKED_CREATOR -> 2
                            else -> candidate.weight
                        }
                    } else {
                        0
                    }

                    // Il Token Voting usa SOLO segnali ad alta intenzionalità dell'utente (Link, Profili Cercati,
                    // Post Salvati, Account Seguiti) ed esclude gli inserzionisti passivi (Brand Affine / Visualizzato)
                    if (isActiveSignal) {
                        entityRawTexts.add(candidate.clusterKey to raw.rawTopic)
                    }

                    val existingKey = if (entityBuckets.containsKey(candidate.clusterKey)) {
                        candidate.clusterKey
                    } else {
                        entityCollapsedIndex[candidate.collapsedKey]
                    }

                    if (existingKey != null) {
                        val acc = entityBuckets[existingKey]!!
                        acc.baseScore += candidate.weight
                        acc.activeScore += activeWeight
                        acc.occurrences += 1
                        acc.distinctCategories.add(candidate.category)
                        if (isActiveSignal) acc.distinctActiveCategories.add(candidate.category)
                        acc.uppercaseAcronyms.addAll(candidate.uppercaseAcronyms)
                    } else {
                        entityBuckets[candidate.clusterKey] = EntityAccumulator(
                            clusterKey = candidate.clusterKey,
                            collapsedKey = candidate.collapsedKey,
                            displayTopic = candidate.displayTopic,
                            baseScore = candidate.weight,
                            activeScore = activeWeight,
                            occurrences = 1,
                            distinctCategories = mutableSetOf(candidate.category),
                            distinctActiveCategories = if (isActiveSignal) mutableSetOf(candidate.category) else mutableSetOf(),
                            uppercaseAcronyms = candidate.uppercaseAcronyms.toMutableSet()
                        )
                        entityCollapsedIndex.putIfAbsent(candidate.collapsedKey, candidate.clusterKey)
                    }
                }

                else -> {
                    // Topic-Native: Collezioni Salvate, Ricerca, Hashtag Salvati/Interesse/Piaciuti, your_topics
                    val candidate = extractCandidate(
                        raw.rawTopic,
                        canonicalCat,
                        raw.weightOverride,
                        raw.isExplicitMetaTopic
                    ) ?: continue

                    val existingKey = if (topicBuckets.containsKey(candidate.clusterKey)) {
                        candidate.clusterKey
                    } else {
                        topicCollapsedIndex[candidate.collapsedKey]
                    }

                    val monthBucket = toMonthBucket(raw.timestampSec)
                    normalizeEpochSec(raw.timestampSec)?.let { sec ->
                        categoryMinTs[canonicalCat] = minOf(categoryMinTs[canonicalCat] ?: sec, sec)
                        categoryMaxTs[canonicalCat] = maxOf(categoryMaxTs[canonicalCat] ?: sec, sec)
                        if (sec < globalMinTs) globalMinTs = sec
                        if (sec > globalMaxTs) globalMaxTs = sec
                    }

                    if (existingKey != null) {
                        val acc = topicBuckets[existingKey]!!
                        acc.baseScore += candidate.weight
                        acc.occurrences += 1
                        acc.distinctTopicCategories.add(candidate.category)
                        if (monthBucket != null) acc.distinctMonths.add(monthBucket)
                        acc.mergedKeys.add(candidate.clusterKey)
                        acc.uppercaseAcronyms.addAll(candidate.uppercaseAcronyms)
                        acc.isExplicitMetaTopic = acc.isExplicitMetaTopic || candidate.isExplicitMetaTopic
                        if ((!acc.hasSpaces && candidate.hasSpaces) || (!acc.hasAccents && candidate.hasAccents)) {
                            acc.displayTopic = candidate.displayTopic
                            acc.hasSpaces = candidate.hasSpaces
                            acc.hasAccents = candidate.hasAccents
                        }
                    } else {
                        topicBuckets[candidate.clusterKey] = MacroClusterAccumulator(
                            clusterKey = candidate.clusterKey,
                            collapsedKey = candidate.collapsedKey,
                            displayTopic = candidate.displayTopic,
                            baseScore = candidate.weight,
                            occurrences = 1,
                            hasAccents = candidate.hasAccents,
                            hasSpaces = candidate.hasSpaces,
                            isExplicitMetaTopic = candidate.isExplicitMetaTopic,
                            distinctTopicCategories = mutableSetOf(candidate.category),
                            distinctMonths = if (monthBucket != null) mutableSetOf(monthBucket) else mutableSetOf(),
                            mergedKeys = mutableSetOf(candidate.clusterKey),
                            uppercaseAcronyms = candidate.uppercaseAcronyms.toMutableSet()
                        )
                        topicCollapsedIndex.putIfAbsent(candidate.collapsedKey, candidate.clusterKey)
                    }
                }
            }
        }

        // Compatta le entità brand simili tra loro con indice O(1) su prefissi di 3 caratteri
        val compactedEntities = compactEntities(entityBuckets.values)
        val entityLookup = EntityLookupIndex(compactedEntities)

        // Chiavi geografiche note dell'utente (da locations_of_interest.json e profile_based_in.json):
        // usate per il Location Cross-Filter affinché le città (es. Bologna, Rimini, Modena, Cesena)
        // non invadano mai la classifica dei Macro-Interessi né il Token Voting.
        val knownLocationKeys = locationBuckets.keys + secondaryLocationBuckets.keys + extraLocationKeys

        // --- FASE 2: CROSS-ENTITY TOKEN VOTING (solo da entità ad alta intenzionalità, escluse le città) ---
        val tokenSupportMap = computeCrossEntityTokenVoting(
            entityRawTexts = entityRawTexts,
            rawLinkTitles = rawLinkTitles,
            entityLookup = entityLookup,
            knownLocationKeys = knownLocationKeys
        )

        // --- FASE 3: CO-OCCORRENZE TITOLARE <-> HASHTAG, HASHTAG <-> HASHTAG, LOCATION CROSS-FILTER & SELF-BRAND FILTER ---
        val topicKeyToOwners = mutableMapOf<String, MutableSet<String>>()
        val topicKeyToMonths = mutableMapOf<String, MutableSet<Int>>()
        val collapsedTopicToKeys = mutableMapOf<String, MutableSet<String>>()
        val tagPostCounts = mutableMapOf<String, Int>()
        val tagPairCoCounts = mutableMapOf<String, MutableMap<String, Int>>()
        val ownerCache = mutableMapOf<String, String?>()
        val tagCache = mutableMapOf<String, String?>()
        var hasAnyTimestamps = topicBuckets.values.any { it.distinctMonths.isNotEmpty() }

        for (post in coOccurrences) {
            val normalizedOwners = post.owners.mapNotNull { rawOwner ->
                ownerCache.getOrPut(rawOwner) {
                    val ownerCand = extractCandidate(rawOwner, CATEGORY_BRAND_VISUALIZZATO, null, false)
                    ownerCand?.let { entityLookup.resolveCanonicalKey(it.clusterKey, it.collapsedKey) }
                }
            }.distinct()

            val postMonth = toMonthBucket(post.timestampSec)
            if (postMonth != null) hasAnyTimestamps = true
            normalizeEpochSec(post.timestampSec)?.let { sec ->
                if (sec < globalMinTs) globalMinTs = sec
                if (sec > globalMaxTs) globalMaxTs = sec
            }

            val postTagKeys = post.hashtags.mapNotNull { rawTag ->
                tagCache.getOrPut(rawTag) {
                    val tagCand = extractCandidate(rawTag, CATEGORY_HASHTAG, null, false)
                    if (tagCand == null || isKnownLocationTopic(tagCand.clusterKey, knownLocationKeys)) null else tagCand.clusterKey
                }
            }.distinct()

            for (tagKey in postTagKeys) {
                if (normalizedOwners.isNotEmpty()) {
                    topicKeyToOwners.getOrPut(tagKey) { mutableSetOf() }.addAll(normalizedOwners)
                }
                if (postMonth != null) {
                    topicKeyToMonths.getOrPut(tagKey) { mutableSetOf() }.add(postMonth)
                }
                collapsedTopicToKeys.getOrPut(tagKey.replace(" ", "")) { mutableSetOf() }.add(tagKey)
                tagPostCounts[tagKey] = (tagPostCounts[tagKey] ?: 0) + 1
            }

            // Registra co-occorrenze Hashtag <-> Hashtag nello stesso post (per Hub Breadth & Redundant Co-Tag Suppression)
            if (postTagKeys.size in 2..20) {
                for (i in postTagKeys.indices) {
                    val t1 = postTagKeys[i]
                    val coMap1 = tagPairCoCounts.getOrPut(t1) { mutableMapOf() }
                    for (j in i + 1 until postTagKeys.size) {
                        val t2 = postTagKeys[j]
                        coMap1[t2] = (coMap1[t2] ?: 0) + 1
                        val coMap2 = tagPairCoCounts.getOrPut(t2) { mutableMapOf() }
                        coMap2[t1] = (coMap2[t1] ?: 0) + 1
                    }
                }
            }
        }

        // Applica Location Cross-Filter e Self-Brand Filter
        val survivingTopics = mutableListOf<MacroClusterAccumulator>()
        for (topic in topicBuckets.values) {
            if (isKnownLocationTopic(topic.clusterKey, knownLocationKeys)) {
                continue
            }

            val ownersForTopic = mutableSetOf<String>()
            topicKeyToOwners[topic.clusterKey]?.let { ownersForTopic.addAll(it) }
            topicKeyToMonths[topic.clusterKey]?.let { topic.distinctMonths.addAll(it) }
            collapsedTopicToKeys[topic.collapsedKey]?.forEach { variantKey ->
                topicKeyToOwners[variantKey]?.let { ownersForTopic.addAll(it) }
                topicKeyToMonths[variantKey]?.let { topic.distinctMonths.addAll(it) }
            }
            topic.distinctOwners.addAll(ownersForTopic)

            val matchedEntity = entityLookup.findMatch(topic.clusterKey, topic.collapsedKey)
            val tokenSupport = tokenSupportMap[topic.clusterKey]?.size ?: 0

            val isBrandSatellite = matchedEntity != null &&
                    topic.distinctOwners.size <= 1 &&
                    tokenSupport < 2 &&
                    !topic.isExplicitMetaTopic

            if (isBrandSatellite) {
                matchedEntity!!.baseScore += topic.baseScore
                matchedEntity.distinctCategories.addAll(topic.distinctTopicCategories)
                if (CATEGORY_RICERCA in topic.distinctTopicCategories) {
                    matchedEntity.activeScore += topic.baseScore
                    matchedEntity.distinctActiveCategories.add(CATEGORY_RICERCA)
                }
            } else {
                survivingTopics.add(topic)
            }
        }

        // --- FASE 4: CLUSTERING DETERMINISTICO INDICIZZATO (PREFISSO + SUFFISSO COMPOSTO + JARO-WINKLER) ---
        val sortedTopics = survivingTopics.sortedWith(
            compareBy<MacroClusterAccumulator> { it.clusterKey.length }
                .thenBy { it.clusterKey }
        )

        val mergedMacroClusters = mutableListOf<MacroClusterAccumulator>()
        val macroByPrefix3 = mutableMapOf<String, MutableList<MacroClusterAccumulator>>()
        val macroByCollapsed = mutableMapOf<String, MacroClusterAccumulator>()
        val shortSingleWordMacros = mutableListOf<MacroClusterAccumulator>() // per suffisso composto / parola interna

        for (candidate in sortedTopics) {
            val candPrefix3 = candidate.clusterKey.take(3)
            var targetCluster = macroByCollapsed[candidate.collapsedKey]

            if (targetCluster == null) {
                // Controlla prima i candidati con stesso prefisso di 3 caratteri (prefisso sicuro + Jaro-Winkler)
                targetCluster = macroByPrefix3[candPrefix3]?.firstOrNull { existing ->
                    shouldMergeMacroClusters(existing, candidate)
                }
            }

            if (targetCluster == null) {
                // Controlla contenimento suffisso/parola intera contro i macro-temi a parola singola (>= 5 char)
                targetCluster = shortSingleWordMacros.firstOrNull { existing ->
                    candidate.clusterKey.endsWith(existing.clusterKey) ||
                            candidate.collapsedKey.endsWith(existing.collapsedKey) ||
                            candidate.clusterKey.split(' ').any { it == existing.clusterKey }
                }
            }

            if (targetCluster != null) {
                targetCluster.baseScore += candidate.baseScore
                targetCluster.occurrences += candidate.occurrences
                targetCluster.distinctTopicCategories.addAll(candidate.distinctTopicCategories)
                targetCluster.distinctOwners.addAll(candidate.distinctOwners)
                targetCluster.distinctMonths.addAll(candidate.distinctMonths)
                targetCluster.mergedKeys.addAll(candidate.mergedKeys)
                targetCluster.uppercaseAcronyms.addAll(candidate.uppercaseAcronyms)
                targetCluster.isExplicitMetaTopic = targetCluster.isExplicitMetaTopic || candidate.isExplicitMetaTopic

                if (targetCluster.collapsedKey == candidate.collapsedKey) {
                    if ((!targetCluster.hasSpaces && candidate.hasSpaces) ||
                        (!targetCluster.hasAccents && candidate.hasAccents)
                    ) {
                        targetCluster.displayTopic = candidate.displayTopic
                        targetCluster.hasSpaces = candidate.hasSpaces
                        targetCluster.hasAccents = candidate.hasAccents
                    }
                }
                targetCluster.displayTopic = applyUppercaseAcronyms(
                    targetCluster.displayTopic,
                    targetCluster.uppercaseAcronyms
                )
            } else {
                candidate.displayTopic = applyUppercaseAcronyms(
                    candidate.displayTopic,
                    candidate.uppercaseAcronyms
                )
                mergedMacroClusters.add(candidate)
                macroByCollapsed.putIfAbsent(candidate.collapsedKey, candidate)
                macroByPrefix3.getOrPut(candPrefix3) { mutableListOf() }.add(candidate)
                if (candidate.clusterKey.length >= 5 && !candidate.clusterKey.contains(' ') && candidate.clusterKey !in UNIVERSAL_STOPWORDS) {
                    shortSingleWordMacros.add(candidate)
                }
            }
        }

        // Calcola Propagazione Brand Attivo -> Macro-Interesse, Diversity Bonus differenziato (Attivi vs Passivi),
        // Token Voting Bonus e applica il Confidence Gate per eliminare hashtag passivi oscuri/casuali.
        val hasCoOccurrenceGraph = coOccurrences.isNotEmpty()
        val validatedMacroClusters = mutableListOf<MacroClusterAccumulator>()

        for (cluster in mergedMacroClusters) {
            val supportCount = tokenSupportMap[cluster.clusterKey]?.size ?: 0
            val hasActiveTopicSource = CATEGORY_SAVED_COLLECTION in cluster.distinctTopicCategories ||
                    CATEGORY_SAVED_HASHTAG in cluster.distinctTopicCategories ||
                    CATEGORY_INTERESTED_HASHTAG in cluster.distinctTopicCategories ||
                    CATEGORY_LIKED_HASHTAG in cluster.distinctTopicCategories
            val hasExplicitUserValidation = cluster.isExplicitMetaTopic ||
                    CATEGORY_RICERCA in cluster.distinctTopicCategories ||
                    CATEGORY_SAVED_COLLECTION in cluster.distinctTopicCategories ||
                    supportCount >= 2

            // Classifica i Titolari co-occorrenti tra ATTIVI (link/ricerche/salvati/seguiti/like) e PASSIVI (solo impressioni ad)
            var activeOwnersCount = 0
            var passiveOwnersCount = 0
            var propagatedFromActiveBrands = 0

            for (ownerKey in cluster.distinctOwners) {
                val entity = entityLookup.getByKey(ownerKey)
                val activeAffinity = entity?.activeAffinityScore ?: 0
                if (activeAffinity > 0) {
                    activeOwnersCount++
                    cluster.activeOwners.add(ownerKey)
                    propagatedFromActiveBrands += minOf(MAX_PROPAGATED_SCORE_PER_BRAND, (activeAffinity + 1) / 2)
                } else {
                    passiveOwnersCount++
                }
            }

            // 1. Compressione sub-lineare del baseScore (più severa se il tema è concentrato in 1 solo mese
            //    come un hype passeggero, solo quando la fonte attiva copre almeno 60 giorni osservati)
            val hasCollectionBoost = CATEGORY_SAVED_COLLECTION in cluster.distinctTopicCategories
            val activeCats = cluster.distinctTopicCategories.filter { it in ACTIVE_TOPIC_CATEGORIES }
            val relevantCats = if (activeCats.isNotEmpty()) activeCats else cluster.distinctTopicCategories.toList()
            val hasObservedMultiMonthSpan = if (relevantCats.any { it in categoryMinTs }) {
                relevantCats.any { cat ->
                    val minT = categoryMinTs[cat]
                    val maxT = categoryMaxTs[cat]
                    minT != null && maxT != null && (maxT - minT) >= MULTI_MONTH_MIN_SPAN_SEC
                }
            } else {
                globalMinTs != Long.MAX_VALUE && (globalMaxTs - globalMinTs) >= MULTI_MONTH_MIN_SPAN_SEC
            }
            val isTemporalSpike = hasAnyTimestamps &&
                    hasObservedMultiMonthSpan &&
                    cluster.distinctMonths.size == 1 &&
                    !hasCollectionBoost
            if (isTemporalSpike && cluster.baseScore > 20) {
                cluster.baseScore = 20 + (kotlin.math.sqrt((cluster.baseScore - 20).toDouble()) * 3.0).toInt()
            } else if (cluster.baseScore > 30) {
                cluster.baseScore = 30 + (kotlin.math.sqrt((cluster.baseScore - 30).toDouble()) * 5.0).toInt()
            }
            if (hasCollectionBoost) {
                cluster.baseScore += 30
            }

            // 2. Temporal Consistency Bonus: premia i veri Macro-Interessi duraturi distribuiti su molti mesi diversi
            if (cluster.distinctMonths.size >= 2) {
                cluster.temporalConsistencyBonus = minOf(
                    MAX_TEMPORAL_CONSISTENCY_BONUS,
                    (cluster.distinctMonths.size - 1) * TEMPORAL_BONUS_PER_EXTRA_MONTH
                )
            }

            // 3. Semantic Hub Bonus: premia i macro-argomenti che fanno da ponte tra molti contesti/co-tag distinti
            val distinctCoTags = mutableSetOf<String>()
            for (k in cluster.mergedKeys) {
                tagPairCoCounts[k]?.keys?.let { distinctCoTags.addAll(it) }
            }
            distinctCoTags.removeAll(cluster.mergedKeys)
            if (distinctCoTags.size >= 5) {
                cluster.semanticHubBonus = minOf(
                    MAX_SEMANTIC_HUB_BONUS,
                    (kotlin.math.sqrt(distinctCoTags.size.toDouble()) * 3.5).toInt()
                )
            }

            // 4. Propagazione Brand -> Macro-Interesse (con tetto globale per evitare overflow da centinaia di creator)
            if (cluster.distinctOwners.size >= 2 || hasExplicitUserValidation) {
                cluster.propagatedBrandScore = minOf(MAX_TOTAL_PROPAGATED_BRAND_SCORE, propagatedFromActiveBrands)
            } else {
                cluster.propagatedBrandScore = 0
            }

            // 2. Author Diversity Bonus differenziato (con tetto per mantenere equilibrio con baseScore e collezioni)
            val activeDiversity = if (activeOwnersCount >= 2) {
                minOf(MAX_ACTIVE_OWNER_DIVERSITY_BONUS, (activeOwnersCount - 1) * ACTIVE_OWNER_DIVERSITY_BONUS)
            } else if (activeOwnersCount == 1 && passiveOwnersCount >= 1) {
                ACTIVE_OWNER_DIVERSITY_BONUS / 2
            } else {
                0
            }
            val passiveDiversity = minOf(
                MAX_PASSIVE_OWNER_DIVERSITY_BONUS,
                (passiveOwnersCount - 1).coerceAtLeast(0) * PASSIVE_OWNER_DIVERSITY_BONUS
            )
            cluster.authorDiversityBonus = activeDiversity + passiveDiversity

            // 3. Tetto al baseScore per temi puramente PASSIVI o single-advertiser
            if (!hasExplicitUserValidation && !hasActiveTopicSource && activeOwnersCount == 0) {
                if (cluster.distinctOwners.size == 1) {
                    cluster.baseScore = minOf(cluster.baseScore, 2)
                } else if (cluster.distinctOwners.size >= 2) {
                    cluster.baseScore = minOf(cluster.baseScore, MAX_PASSIVE_AD_BASE_SCORE)
                }
            } else if (!hasExplicitUserValidation && cluster.distinctOwners.size == 1 && !hasActiveTopicSource) {
                cluster.baseScore = minOf(cluster.baseScore, 2)
            } else if (!hasExplicitUserValidation && cluster.distinctOwners.size == 1 && hasActiveTopicSource) {
                // Anche in post piaciuti/salvati, un hashtag usato da 1 solo creator (es. tag personale di un influencer)
                // non deve dominare sui veri macro-interessi condivisi da più creator
                cluster.baseScore = minOf(cluster.baseScore, 6)
            }

            // 4. Bonus da Cross-Entity Token Voting
            if (supportCount >= 2) {
                cluster.tokenVotingBonus = minOf(MAX_TOKEN_VOTE_BONUS, supportCount * TOKEN_VOTE_WEIGHT)
            }

            // 5. Confidence Gate anti-rumore passivo:
            //    Passano i temi validati esplicitamente (collezioni salvate, ricerche, your_topics, token voting),
            //    i temi provenienti da interazioni attive (saved_posts, liked_posts, Vedi altro) con evidenza multi-post/multi-autore,
            //    oppure temi con forte ricorrenza trasversale (>= 3 autori e >= 4 occorrenze).
            val passesConfidenceGate = if (!hasCoOccurrenceGraph) {
                true
            } else {
                hasExplicitUserValidation ||
                        (hasActiveTopicSource && (cluster.distinctOwners.size >= 2 || cluster.occurrences >= 3)) ||
                        (activeOwnersCount >= 1 && (cluster.distinctOwners.size >= 2 || cluster.occurrences >= 2)) ||
                        (cluster.distinctOwners.size >= 3 && cluster.occurrences >= 4)
            }

            if (passesConfidenceGate) {
                validatedMacroClusters.add(cluster)
            }
        }

        // Se il Confidence Gate ha filtrato quasi tutto (es. utente che non clicca mai link né cerca nulla),
        // usa un fallback controllato ai cluster con almeno 2 occorrenze per non lasciare vuota la lista.
        val effectiveMacroClusters = if (validatedMacroClusters.isNotEmpty()) {
            validatedMacroClusters
        } else {
            mergedMacroClusters.filter { it.occurrences >= 2 }.ifEmpty { mergedMacroClusters }
        }

        // Fallback elegante per archivi GDPR sparsi privi di hashtag/ricerche/your_topics:
        // usa i token condivisi (>= 2 entità) o, in ultima istanza, le entità cross-source più forti
        val finalMacroPool = effectiveMacroClusters.toMutableList()
        if (finalMacroPool.isEmpty()) {
            val fallbackTokens = tokenSupportMap.entries
                .filter { it.value.size >= 2 && it.key.length >= 4 }
                .sortedByDescending { it.value.size }
                .take(MAX_MACRO_INTERESTS)

            if (fallbackTokens.isNotEmpty()) {
                for ((tokenKey, entities) in fallbackTokens) {
                    finalMacroPool.add(
                        MacroClusterAccumulator(
                            clusterKey = tokenKey,
                            collapsedKey = tokenKey,
                            displayTopic = formatDisplayTopic(tokenKey, emptySet()),
                            baseScore = entities.size * TOKEN_VOTE_WEIGHT,
                            occurrences = entities.size,
                            hasAccents = false,
                            hasSpaces = false,
                            isExplicitMetaTopic = false
                        )
                    )
                }
            } else {
                for (entity in compactedEntities.sortedByDescending { it.affinityScore }.take(MAX_MACRO_INTERESTS)) {
                    finalMacroPool.add(
                        MacroClusterAccumulator(
                            clusterKey = entity.clusterKey,
                            collapsedKey = entity.collapsedKey,
                            displayTopic = applyUppercaseAcronyms(entity.displayTopic, entity.uppercaseAcronyms),
                            baseScore = entity.affinityScore,
                            occurrences = entity.occurrences,
                            hasAccents = false,
                            hasSpaces = entity.displayTopic.contains(" "),
                            isExplicitMetaTopic = false
                        )
                    )
                }
            }
        }

        // Deduplicazione per prefisso nei bucket geografici (primario da profile_based_in vs secondari)
        fun mergeLocationBucket(buckets: Map<String, MacroClusterAccumulator>): List<MacroClusterAccumulator> {
            val sorted = buckets.values.sortedWith(
                compareBy<MacroClusterAccumulator> { it.clusterKey.length }.thenBy { it.clusterKey }
            )
            val merged = mutableListOf<MacroClusterAccumulator>()
            for (loc in sorted) {
                val targetLoc = merged.firstOrNull { existing ->
                    existing.clusterKey == loc.clusterKey ||
                            (existing.clusterKey.length >= 3 && loc.clusterKey.startsWith("${existing.clusterKey} "))
                }
                if (targetLoc != null) {
                    targetLoc.baseScore += loc.baseScore
                    targetLoc.occurrences += loc.occurrences
                } else {
                    merged.add(loc)
                }
            }
            return merged
        }

        val mergedPrimaryLocations = mergeLocationBucket(locationBuckets)
        val mergedSecondaryLocations = mergeLocationBucket(secondaryLocationBuckets)

        // Ordinamento iniziale + Redundant Co-Tag Suppression (P(Parent | Child) >= 0.60):
        // se un tag secondario (es. nome di un personaggio/attore di una serie) compare quasi sempre SOLO
        // dentro post che contengono già un tema più forte, viene soppresso per non occupare 5-6 posti in Top-15.
        val preRankedMacros = finalMacroPool
            .sortedWith(
                compareByDescending<MacroClusterAccumulator> { it.totalScore }
                    .thenByDescending { it.distinctMonths.size }
                    .thenByDescending { it.activeOwners.size }
                    .thenByDescending { it.distinctOwners.size }
                    .thenByDescending { it.occurrences }
                    .thenBy { it.displayTopic }
            )

        val selectedMacros = mutableListOf<MacroClusterAccumulator>()
        for (candidate in preRankedMacros) {
            if (selectedMacros.size >= MAX_MACRO_INTERESTS) break

            val isProtectedExplicit = CATEGORY_SAVED_COLLECTION in candidate.distinctTopicCategories ||
                    CATEGORY_RICERCA in candidate.distinctTopicCategories ||
                    candidate.isExplicitMetaTopic

            val isRedundantChild = if (isProtectedExplicit || tagPostCounts.isEmpty()) {
                false
            } else {
                val candPosts = candidate.mergedKeys.sumOf { tagPostCounts[it] ?: 0 }
                if (candPosts < REDUNDANT_COTAG_MIN_POSTS) {
                    false
                } else {
                    selectedMacros.any { parent ->
                        var coCount = 0
                        for (ck in candidate.mergedKeys) {
                            val coMap = tagPairCoCounts[ck] ?: continue
                            for (pk in parent.mergedKeys) {
                                coCount += coMap[pk] ?: 0
                            }
                        }
                        (coCount.toDouble() / candPosts.toDouble()) >= REDUNDANT_COTAG_THRESHOLD
                    }
                }
            }

            if (!isRedundantChild) {
                selectedMacros.add(candidate)
            }
        }

        val topMacroInterests = selectedMacros.take(MAX_MACRO_INTERESTS)

        val locationComparator = compareByDescending<MacroClusterAccumulator> { it.baseScore }
            .thenByDescending { it.occurrences }
            .thenBy { it.displayTopic }

        val topPrimaryLocations = mergedPrimaryLocations
            .sortedWith(locationComparator)
            .take(MAX_PRIMARY_LOCATIONS)

        val secondaryCap = (MAX_LOCATIONS - topPrimaryLocations.size).coerceAtLeast(0)
        val topSecondaryLocations = mergedSecondaryLocations
            .filter { sec ->
                topPrimaryLocations.none { prim ->
                    sec.clusterKey == prim.clusterKey ||
                            (prim.clusterKey.length >= 3 && sec.clusterKey.startsWith("${prim.clusterKey} ")) ||
                            (sec.clusterKey.length >= 3 && prim.clusterKey.startsWith("${sec.clusterKey} "))
                }
            }
            .sortedWith(locationComparator)
            .take(secondaryCap)

        val finalEntities = mutableListOf<UserInterestEntity>()
        topMacroInterests.forEachIndexed { index, cluster ->
            finalEntities.add(
                UserInterestEntity(
                    category = CATEGORY_MACRO_INTEREST,
                    topic = cluster.displayTopic,
                    extractedAt = baseTimestamp - index
                )
            )
        }
        topPrimaryLocations.forEachIndexed { locIndex, locCluster ->
            finalEntities.add(
                UserInterestEntity(
                    category = CATEGORY_LOCATION,
                    topic = locCluster.displayTopic,
                    extractedAt = baseTimestamp - (topMacroInterests.size + locIndex)
                )
            )
        }
        topSecondaryLocations.forEachIndexed { secIndex, secCluster ->
            finalEntities.add(
                UserInterestEntity(
                    category = CATEGORY_SECONDARY_LOCATION,
                    topic = secCluster.displayTopic,
                    extractedAt = baseTimestamp - (topMacroInterests.size + topPrimaryLocations.size + secIndex)
                )
            )
        }

        return finalEntities
    }

    /**
     * Compatta i brand/entità per prefisso e fuzzy matching usando un indice O(1) su `collapsedKey`
     * e prefissi di 3 caratteri (evitando confronti O(N²) su archivi con migliaia di creator).
     */
    private fun compactEntities(entities: Collection<EntityAccumulator>): List<EntityAccumulator> {
        val sorted = entities.sortedWith(compareBy<EntityAccumulator> { it.clusterKey.length }.thenBy { it.clusterKey })
        val merged = mutableListOf<EntityAccumulator>()
        val byCollapsed = mutableMapOf<String, EntityAccumulator>()
        val byPrefix3 = mutableMapOf<String, MutableList<EntityAccumulator>>()

        for (cand in sorted) {
            val p3 = cand.clusterKey.take(3)
            val target = byCollapsed[cand.collapsedKey] ?: byPrefix3[p3]?.firstOrNull { existing ->
                existing.clusterKey == cand.clusterKey ||
                        (existing.clusterKey.length >= 5 && (cand.clusterKey.startsWith(existing.clusterKey) || cand.collapsedKey.startsWith(existing.collapsedKey))) ||
                        (existing.clusterKey.length >= 3 && cand.clusterKey.startsWith("${existing.clusterKey} ")) ||
                        isFuzzyMatch(existing.clusterKey, cand.clusterKey)
            }
            if (target != null) {
                target.baseScore += cand.baseScore
                target.activeScore += cand.activeScore
                target.occurrences += cand.occurrences
                target.distinctCategories.addAll(cand.distinctCategories)
                target.distinctActiveCategories.addAll(cand.distinctActiveCategories)
                target.uppercaseAcronyms.addAll(cand.uppercaseAcronyms)
            } else {
                merged.add(cand)
                byCollapsed.putIfAbsent(cand.collapsedKey, cand)
                byPrefix3.getOrPut(p3) { mutableListOf() }.add(cand)
            }
        }
        return merged
    }

    /**
     * Indice veloce per il lookup O(1) / sub-lineare delle entità compattate durante il
     * Self-Brand Filter, la costruzione del grafo di co-occorrenza e il Token Voting.
     */
    private inner class EntityLookupIndex(entities: List<EntityAccumulator>) {
        private val byKey = HashMap<String, EntityAccumulator>(entities.size * 2)
        private val byCollapsed = HashMap<String, EntityAccumulator>(entities.size * 2)
        private val byPrefix3 = HashMap<String, MutableList<EntityAccumulator>>()
        private val longBrandKeys = ArrayList<EntityAccumulator>()

        init {
            for (e in entities) {
                byKey.putIfAbsent(e.clusterKey, e)
                byCollapsed.putIfAbsent(e.collapsedKey, e)
                byPrefix3.getOrPut(e.clusterKey.take(3)) { mutableListOf() }.add(e)
                if (e.clusterKey.length >= 5 && !e.clusterKey.contains(' ')) {
                    longBrandKeys.add(e)
                }
            }
        }

        fun getByKey(key: String): EntityAccumulator? = byKey[key] ?: byCollapsed[key.replace(" ", "")]

        fun resolveCanonicalKey(ownerKey: String, ownerCollapsed: String): String {
            return findMatch(ownerKey, ownerCollapsed)?.clusterKey ?: ownerKey
        }

        fun findMatch(key: String, collapsedKey: String): EntityAccumulator? {
            byKey[key]?.let { return it }
            byCollapsed[collapsedKey]?.let { return it }

            val p3 = key.take(3)
            byPrefix3[p3]?.firstOrNull { entity ->
                (entity.clusterKey.length >= 5 && (key.startsWith(entity.clusterKey) || collapsedKey.startsWith(entity.collapsedKey))) ||
                        (key.length >= 5 && (entity.clusterKey.startsWith(key) || entity.collapsedKey.startsWith(collapsedKey))) ||
                        (entity.clusterKey.length >= 3 && key.startsWith("${entity.clusterKey} ")) ||
                        isFuzzyMatch(entity.clusterKey, key)
            }?.let { return it }

            // Controllo substring solo per hashtag lunghi (>= 8 char, es. "wearemageneus" contiene "magene")
            if (collapsedKey.length >= 8) {
                longBrandKeys.firstOrNull { entity ->
                    collapsedKey.contains(entity.collapsedKey)
                }?.let { return it }
            }
            return null
        }
    }

    /**
     * Calcola il Cross-Entity Token Voting: estrae i token significativi dai nomi composti di entità
     * ad alta intenzionalità e dai titoli web visitati, escludendo località geografiche note e
     * impedendo a un brand di votare per il proprio stesso nome.
     */
    private fun computeCrossEntityTokenVoting(
        entityRawTexts: List<Pair<String, String>>,
        rawLinkTitles: List<String>,
        entityLookup: EntityLookupIndex,
        knownLocationKeys: Set<String>
    ): Map<String, MutableSet<String>> {
        val tokenToEntities = mutableMapOf<String, MutableSet<String>>()

        fun processText(canonicalOwnerKey: String, rawText: String) {
            val fixed = fixMetaEncoding(rawText).trim()
            if (fixed.isEmpty() || hasNonLatinLetters(fixed) || isUrlOrEmail(fixed) || isTechnicalNoise(fixed)) return

            val cleaned = cleanRawString(fixed.replace(DOTTED_CORPORATE_REGEX, " "))
            val tokens = cleaned.split(' ').filter { it.isNotBlank() }
            if (tokens.size < 2) return

            for (rawTok in tokens) {
                val key = toAccentFreeKey(rawTok)
                if (key.length < 4 && key !in KNOWN_SHORT_ACRONYMS) continue
                if (key in UNIVERSAL_STOPWORDS ||
                    key in NEUTRAL_CONNECTORS ||
                    key in CORPORATE_MARKETING_SUFFIXES ||
                    key in GENERIC_CORPORATE_ONLY_WORDS ||
                    key in GENERIC_LINK_SEGMENTS ||
                    key in NON_TOPIC_VOTING_TOKENS ||
                    key in METADATA_KEYS ||
                    isKnownLocationTopic(key, knownLocationKeys)
                ) {
                    continue
                }
                if (key.none { it.isLetter() }) continue

                if (key == canonicalOwnerKey ||
                    (canonicalOwnerKey.length >= 4 && key.startsWith(canonicalOwnerKey)) ||
                    (key.length >= 4 && canonicalOwnerKey.startsWith(key))
                ) {
                    continue
                }

                tokenToEntities.getOrPut(key) { mutableSetOf() }.add(canonicalOwnerKey)
            }
        }

        for ((rawOwnerKey, rawText) in entityRawTexts) {
            val canonicalOwner = entityLookup.resolveCanonicalKey(rawOwnerKey, rawOwnerKey.replace(" ", ""))
            processText(canonicalOwner, rawText)
        }
        rawLinkTitles.forEachIndexed { idx, title ->
            val linkOwner = extractCandidate(title, CATEGORY_LINK_VISITATO, null, false)?.let {
                entityLookup.resolveCanonicalKey(it.clusterKey, it.collapsedKey)
            } ?: "link_$idx"
            processText(linkOwner, title)
        }

        return tokenToEntities
    }

    /**
     * Verifica se una chiave topic corrisponde a una località geografica (sia nella Geographic Stop-List
     * universale di regioni/città sia nelle località estratte da `locations_of_interest.json` / `profile_based_in.json`).
     */
    private fun isKnownLocationTopic(topicKey: String, knownLocationKeys: Set<String>): Boolean {
        val collapsed = topicKey.replace(" ", "")
        if (topicKey in GEOGRAPHIC_STOPWORDS || collapsed in GEOGRAPHIC_STOPWORDS) {
            return true
        }
        val tokens = topicKey.split(' ').filter { it.isNotBlank() && it !in NEUTRAL_CONNECTORS }
        if (tokens.isNotEmpty() && tokens.all { it in GEOGRAPHIC_STOPWORDS || it in UNIVERSAL_STOPWORDS }) {
            return true
        }
        if (knownLocationKeys.isEmpty()) return false
        if (topicKey in knownLocationKeys) return true
        return knownLocationKeys.any { locKey ->
            val locCollapsed = locKey.replace(" ", "")
            collapsed == locCollapsed ||
                    (locKey.length >= 4 && (topicKey.startsWith("$locKey ") || topicKey.endsWith(" $locKey"))) ||
                    (topicKey.length >= 4 && (locKey.startsWith("$topicKey ") || locKey.endsWith(" $topicKey")))
        }
    }

    /**
     * Estrae tutte le componenti geografiche (città, provincia, regione) da una voce di
     * `locations_of_interest.json` / `profile_based_in.json` (es. "Rimini, Emilia-Romagna, Italy" -> ["rimini", "emilia romagna"]).
     */
    private fun extractAllLocationKeys(rawLocation: String): List<String> {
        val fixed = fixMetaEncoding(rawLocation).trim()
        if (fixed.isEmpty() || hasNonLatinLetters(fixed) || isUrlOrEmail(fixed) || isTechnicalNoise(fixed)) {
            return emptyList()
        }
        return fixed.split(',', '-', '/', '|')
            .map { cleanRawString(it) }
            .map { toAccentFreeKey(it) }
            .filter {
                it.length in 3..45 &&
                        it !in setOf("italia", "italy", "locations", "profile based in") &&
                        it !in METADATA_KEYS
            }
            .distinct()
    }

    /**
     * Indica se la categoria Entity-Native rappresenta un segnale esplicito dell'utente
     * (escludendo gli inserzionisti passivi come `Brand Affine` e `Brand Visualizzato`).
     */
    private fun isHighIntentEntityCategory(category: String): Boolean = when (category) {
        CATEGORY_LINK_VISITATO,
        CATEGORY_PROFILO_CERCATO,
        CATEGORY_POST_SALVATO,
        CATEGORY_ACCOUNT_SEGUITO,
        CATEGORY_LIKED_CREATOR -> true
        else -> false
    }

    /**
     * Determina se una categoria canonica è di tipo Entity-Native (brand/account/sito) anziché Topic-Native.
     */
    fun isEntityNativeCategory(category: String): Boolean = when (category) {
        CATEGORY_LINK_VISITATO,
        CATEGORY_PROFILO_CERCATO,
        CATEGORY_POST_SALVATO,
        CATEGORY_BRAND_VISUALIZZATO,
        CATEGORY_BRAND_AFFINE,
        CATEGORY_BRAND,
        CATEGORY_ACCOUNT_SEGUITO,
        CATEGORY_LIKED_CREATOR -> true
        else -> false
    }

    /**
     * Normalizza un singolo topic restituendo l'etichetta pulita e formattata in Title Case,
     * oppure `null` se la stringa appartiene alla Blacklist Universale o al rumore tecnico.
     */
    fun normalizeSingleTopic(rawTopic: String, category: String = CATEGORY_HASHTAG): String? {
        val canonicalCat = resolveCanonicalCategory(category) ?: CATEGORY_HASHTAG
        if (canonicalCat == CATEGORY_LOCATION || canonicalCat == CATEGORY_SECONDARY_LOCATION) {
            return normalizeLocation(rawTopic)
        }
        val candidate = extractCandidate(rawTopic, canonicalCat, null, false) ?: return null
        return applyUppercaseAcronyms(candidate.displayTopic, candidate.uppercaseAcronyms)
    }

    /**
     * Calcola la chiave di clustering normalizzata (con stripping di cifre finali e suffissi social)
     * per una stringa grezza, oppure restituisce `null` se scartata dalla blacklist.
     */
    fun computeClusterKey(rawTopic: String, category: String = CATEGORY_HASHTAG): String? {
        val canonicalCat = resolveCanonicalCategory(category) ?: CATEGORY_HASHTAG
        return extractCandidate(rawTopic, canonicalCat, null, false)?.clusterKey
    }

    /**
     * Implementazione leggera in Kotlin puro della similarità di Jaro-Winkler tra due stringhe [s1] e [s2].
     */
    fun jaroWinklerSimilarity(s1: String, s2: String): Double {
        val a = s1.lowercase(Locale.ROOT)
        val b = s2.lowercase(Locale.ROOT)
        if (a == b) return 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0

        val matchDistance = (maxOf(a.length, b.length) / 2) - 1
        val aMatches = BooleanArray(a.length)
        val bMatches = BooleanArray(b.length)

        var matches = 0
        for (i in a.indices) {
            val start = maxOf(0, i - matchDistance)
            val end = minOf(i + matchDistance + 1, b.length)
            for (j in start until end) {
                if (bMatches[j]) continue
                if (a[i] != b[j]) continue
                aMatches[i] = true
                bMatches[j] = true
                matches++
                break
            }
        }

        if (matches == 0) return 0.0

        var t = 0
        var k = 0
        for (i in a.indices) {
            if (!aMatches[i]) continue
            while (!bMatches[k]) k++
            if (a[i] != b[k]) t++
            k++
        }

        val m = matches.toDouble()
        val transpositions = t / 2.0
        val jaro = ((m / a.length) + (m / b.length) + ((m - transpositions) / m)) / 3.0

        var prefix = 0
        val maxPrefix = minOf(4, minOf(a.length, b.length))
        while (prefix < maxPrefix && a[prefix] == b[prefix]) {
            prefix++
        }

        return jaro + prefix * 0.1 * (1.0 - jaro)
    }

    /**
     * Verifica se il cluster candidato più lungo [candidate] deve essere assorbito nel macro-cluster [existing]:
     * 1. Match esatto / collapsed (senza spazi).
     * 2. Match per prefisso sicuro (`shortKey >= 5` o `"<shortKey> "`).
     * 3. Match per suffisso composto o parola intera (`cycling` assorbe `roadcycling`, `indoorcycling`, `gravelcycling`;
     *    `gaming` assorbe `pcgaming`, `retrogaming`; `cooking` assorbe `homecooking`).
     * 4. Fuzzy matching con Jaro-Winkler (`>= 0.90`, lunghezza `>= 5`, primi 3 caratteri condivisi).
     */
    private fun shouldMergeMacroClusters(
        existing: MacroClusterAccumulator,
        candidate: MacroClusterAccumulator
    ): Boolean {
        val shortKey = existing.clusterKey
        val longKey = candidate.clusterKey

        if (shortKey == longKey || existing.collapsedKey == candidate.collapsedKey) {
            return true
        }

        // 1. Prefisso sicuro o plurale regolare su radice >= 4 (es. book <- books, bike <- bikes, game <- games)
        if (shortKey.length >= 4 && !shortKey.contains(' ') && (longKey == "${shortKey}s" || longKey == "${shortKey}es")) {
            return true
        }
        if (shortKey.length >= 5 && (longKey.startsWith(shortKey) || candidate.collapsedKey.startsWith(existing.collapsedKey))) {
            return true
        }
        if (shortKey.length >= 3 && longKey.startsWith("$shortKey ")) {
            return true
        }

        // 2. Suffisso composto / parola intera per macro-temi (es. cycling <- roadcycling, gaming <- pcgaming)
        if (shortKey.length >= 5 && !shortKey.contains(' ') && shortKey !in UNIVERSAL_STOPWORDS) {
            if (longKey.endsWith(shortKey) ||
                candidate.collapsedKey.endsWith(existing.collapsedKey) ||
                longKey.split(' ').any { it == shortKey }
            ) {
                return true
            }
        }

        // 3. Fuzzy matching Jaro-Winkler
        return isFuzzyMatch(shortKey, longKey)
    }

    private fun isFuzzyMatch(shortKey: String, longKey: String): Boolean {
        if (shortKey.length < 5 || longKey.length < 5) return false
        if (!shortKey.regionMatches(0, longKey, 0, 3, ignoreCase = true)) return false

        val shortFirstWord = shortKey.substringBefore(' ')
        val longFirstWord = longKey.substringBefore(' ')
        if (shortKey.contains(' ') && longKey.contains(' ') && shortFirstWord == longFirstWord) {
            val shortRest = shortKey.substringAfter(' ').trim()
            val longRest = longKey.substringAfter(' ').trim()
            if (shortRest.length >= 3 && longRest.length >= 3 &&
                !shortRest.regionMatches(0, longRest, 0, 3, ignoreCase = true)
            ) {
                return false
            }
        }

        return jaroWinklerSimilarity(shortKey, longKey) >= 0.90
    }

    /**
     * Estrae e pulisce un candidato applicando la Blacklist Universale, la pulizia di brand/link
     * e lo stripping di cifre finali e suffissi social.
     */
    private fun extractCandidate(
        rawInput: String,
        category: String,
        weightOverride: Int?,
        isExplicitMetaTopic: Boolean
    ): CleanedCandidate? {
        val fixed = fixMetaEncoding(rawInput).trim()
        if (fixed.isEmpty()) return null
        if (hasNonLatinLetters(fixed)) return null
        if (isUrlOrEmail(fixed)) return null

        val preProcessed = if (category == CATEGORY_LINK_VISITATO) {
            extractBestLinkSegment(fixed) ?: return null
        } else {
            fixed
        }

        if (isUrlOrEmail(preProcessed) || isTechnicalNoise(preProcessed)) return null

        val originalAcronyms = detectOriginalAcronyms(preProcessed)
        val withoutDottedCorp = preProcessed.replace(DOTTED_CORPORATE_REGEX, " ")

        val cleaned = cleanRawString(withoutDottedCorp)
        if (!isValidTopicLength(cleaned, originalAcronyms)) return null
        if (cleaned.none { it.isLetter() }) return null
        if (isTechnicalNoise(cleaned)) return null

        val isBrandCategory = isEntityNativeCategory(category)
        val brandCleaned = cleanCorporateTokens(cleaned, isBrandCategory) ?: return null
        if (!isValidTopicLength(brandCleaned, originalAcronyms)) return null
        if (isTechnicalNoise(brandCleaned) || isOnlyStopwordsOrGeneric(brandCleaned, isBrandCategory)) {
            return null
        }

        val stripped = stripTrailingDigitsAndSuffixes(brandCleaned)
        if (!isValidTopicLength(stripped, originalAcronyms)) return null
        if (stripped.none { it.isLetter() }) return null
        if (isTechnicalNoise(stripped) || isOnlyStopwordsOrGeneric(stripped, isBrandCategory)) {
            return null
        }

        val clusterKey = toAccentFreeKey(stripped)
        if (!isValidTopicLength(clusterKey, originalAcronyms) || clusterKey in UNIVERSAL_STOPWORDS) return null

        val collapsedKey = clusterKey.replace(" ", "")
        if (!isValidTopicLength(collapsedKey, originalAcronyms) || collapsedKey in UNIVERSAL_STOPWORDS) return null

        val displayTopic = formatDisplayTopic(stripped, originalAcronyms)
        val weight = weightOverride ?: getCategoryDefaultWeight(category)

        return CleanedCandidate(
            clusterKey = clusterKey,
            collapsedKey = collapsedKey,
            displayTopic = displayTopic,
            category = category,
            weight = weight,
            hasAccents = stripped.any { it.code > 127 },
            hasSpaces = stripped.contains(" "),
            uppercaseAcronyms = originalAcronyms,
            isExplicitMetaTopic = isExplicitMetaTopic
        )
    }

    /**
     * Per `link_history.json`: spezza il titolo sui separatori (`|`, `—`, ` - `) ed estrae il segmento
     * più pulito e compatto scartando segmenti generici (`Home`, `Link in Bio`, `Accedi`, ecc.).
     */
    fun extractBestLinkSegment(rawTitle: String): String? {
        val normalized = rawTitle
            .replace('’', '\'')
            .replace('‘', '\'')
            .trim()

        if (isTechnicalNoise(normalized)) return null

        val rawSegments = if (LINK_SEPARATOR_REGEX.containsMatchIn(normalized)) {
            normalized.split(LINK_SEPARATOR_REGEX)
        } else {
            listOf(normalized)
        }

        val validSegments = mutableListOf<String>()

        for (seg in rawSegments) {
            var cleanedSeg = seg.trim()
                .replace(WWW_PREFIX_REGEX, "")
                .replace(TLD_SUFFIX_REGEX, "")
                .replace(DOTTED_CORPORATE_REGEX, " ")
                .trim()

            cleanedSeg = cleanRawString(cleanedSeg)
            if (cleanedSeg.length !in 3..45) continue
            if (cleanedSeg.none { it.isLetter() }) continue
            if (isTechnicalNoise(cleanedSeg)) continue

            val lowerSeg = cleanedSeg.lowercase(Locale.ROOT)
            if (lowerSeg in GENERIC_LINK_SEGMENTS || lowerSeg in UNIVERSAL_STOPWORDS) continue

            val corpCleaned = cleanCorporateTokens(cleanedSeg, isBrandCategory = false) ?: continue
            val strippedSeg = stripTrailingDigitsAndSuffixes(corpCleaned)
            val lowerStripped = strippedSeg.lowercase(Locale.ROOT)
            if (strippedSeg.length < 3 ||
                lowerStripped in GENERIC_LINK_SEGMENTS ||
                isOnlyStopwordsOrGeneric(strippedSeg, isBrandCategory = false)
            ) {
                continue
            }

            validSegments.add(strippedSeg)
        }

        if (validSegments.isEmpty()) return null

        return validSegments.minWithOrNull(
            compareBy<String> { it.split(" ").size }
                .thenBy { it.length }
        )
    }

    /**
     * Rimuove cifre finali attaccate alla parola (`magene500` -> `magene`, `gamer2025` -> `gamer`)
     * e suffissi social universali (`lover`, `life`, `gram`, `photography`, `official`, `italia`, ecc.).
     */
    fun stripTrailingDigitsAndSuffixes(input: String): String {
        var current = input.trim()

        for (iteration in 0 until 4) {
            val previous = current

            if (current.contains(' ')) {
                val tokens = current.split(' ').filter { it.isNotBlank() }
                if (tokens.size >= 2) {
                    val lastLower = tokens.last().lowercase(Locale.ROOT)
                    val remaining = tokens.dropLast(1).joinToString(" ").trim()
                    val remainingLower = remaining.lowercase(Locale.ROOT)

                    val isPureNumberToken = lastLower.all { it.isDigit() } && remaining.length >= 4
                    val isSocialSuffixToken = (lastLower in SOCIAL_SUFFIXES || lastLower in SPACE_SEPARATED_EXTRA_SUFFIXES) &&
                            (remaining.length >= 3 || remainingLower in KNOWN_SHORT_ACRONYMS) &&
                            !(lastLower == "tv" && remainingLower.endsWith("serie"))

                    if (isPureNumberToken || isSocialSuffixToken) {
                        current = remaining
                        continue
                    }
                }
            }

            val withoutTrailingDigits = current.dropLastWhile { it.isDigit() }
            if (withoutTrailingDigits.length < current.length &&
                withoutTrailingDigits.lastOrNull()?.isLetter() == true
            ) {
                val lastWordRoot = withoutTrailingDigits.substringAfterLast(' ')
                if (lastWordRoot.length >= 4) {
                    current = withoutTrailingDigits.trim()
                    continue
                }
            }

            val prefixBeforeLastWord = if (current.contains(' ')) {
                current.substringBeforeLast(' ') + " "
            } else {
                ""
            }
            val lastWord = current.substringAfterLast(' ')
            val lastWordLower = lastWord.lowercase(Locale.ROOT)

            var strippedLastWord: String? = null
            for (suffix in SOCIAL_SUFFIXES) {
                if (lastWordLower.endsWith(suffix) && lastWord.length > suffix.length) {
                    val root = lastWord.dropLast(suffix.length)
                    val rootLower = root.lowercase(Locale.ROOT)

                    if (canStripAttachedSuffix(lastWordLower, rootLower, suffix)) {
                        strippedLastWord = root
                        break
                    }
                }
            }

            if (strippedLastWord != null) {
                current = (prefixBeforeLastWord + strippedLastWord).trim()
                continue
            }

            if (current == previous) break
        }

        return current
    }

    private fun canStripAttachedSuffix(
        fullWordLower: String,
        rootLower: String,
        suffix: String
    ): Boolean {
        if (rootLower.none { it.isLetter() }) return false

        return when (suffix) {
            "us" -> false
            "it" -> rootLower.length >= 4 && PROTECTED_IT_ENDINGS.none { fullWordLower.endsWith(it) }
            "uk", "tv" -> rootLower.length >= 4
            "pro", "fan", "hub", "lab", "tok" -> rootLower.length >= 4
            "edit", "edits" -> rootLower.length >= 4 && fullWordLower !in setOf("credit", "credits", "reddit", "accredit", "audit", "audits")
            "gram" -> (rootLower.length >= 4 && rootLower !in EXCLUDED_GRAM_ROOTS) ||
                    (rootLower.length == 3 && rootLower !in EXCLUDED_THREE_LETTER_ROOTS)
            else -> rootLower.length >= 4 ||
                    (rootLower.length == 3 &&
                            suffix in THREE_LETTER_ROOT_ALLOWED_SUFFIXES &&
                            rootLower !in EXCLUDED_THREE_LETTER_ROOTS)
        }
    }

    private fun cleanCorporateTokens(input: String, isBrandCategory: Boolean): String? {
        val tokens = input.split(' ').filter { it.isNotBlank() }.toMutableList()
        if (tokens.isEmpty()) return null

        if (isBrandCategory) {
            tokens.removeAll { it.lowercase(Locale.ROOT) in LEGAL_ENTITY_SUFFIXES }
            while (tokens.isNotEmpty() && tokens.last().lowercase(Locale.ROOT) in CORPORATE_MARKETING_SUFFIXES) {
                tokens.removeAt(tokens.lastIndex)
            }
        } else {
            while (tokens.size > 1 && tokens.last().lowercase(Locale.ROOT) in LEGAL_ENTITY_SUFFIXES) {
                tokens.removeAt(tokens.lastIndex)
            }
        }

        if (tokens.isEmpty()) return null
        return tokens.joinToString(" ").trim()
    }

    private fun isOnlyStopwordsOrGeneric(input: String, isBrandCategory: Boolean): Boolean {
        val lower = input.lowercase(Locale.ROOT).trim()
        if (lower in UNIVERSAL_STOPWORDS || lower in METADATA_KEYS) return true

        val tokens = lower.split(' ').filter { it.isNotBlank() && it !in NEUTRAL_CONNECTORS }
        if (tokens.isEmpty()) return true

        if (tokens.size == 1) {
            val single = tokens.first()
            if (single in UNIVERSAL_STOPWORDS || single in METADATA_KEYS || single in LEGAL_ENTITY_SUFFIXES) {
                return true
            }
            if (isBrandCategory && single in GENERIC_CORPORATE_ONLY_WORDS) {
                return true
            }
        }

        val blacklist = if (isBrandCategory) {
            GENERIC_CORPORATE_ONLY_WORDS
        } else {
            UNIVERSAL_STOPWORDS + LEGAL_ENTITY_SUFFIXES
        }

        return tokens.all { it in blacklist }
    }

    private fun normalizeLocation(rawLocation: String): String? {
        val fixed = fixMetaEncoding(rawLocation).trim()
        if (fixed.isEmpty() || hasNonLatinLetters(fixed) || isUrlOrEmail(fixed)) return null
        if (isTechnicalNoise(fixed)) return null

        // Estrae la città primaria prima della virgola (es. "Bologna, Emilia-Romagna, Italy" -> "Bologna")
        val primarySegment = fixed.substringBefore(',').trim()
        val withoutCountry = primarySegment.replace(COUNTRY_SUFFIX_REGEX, "").trim()
        val candidate = if (withoutCountry.length >= 3) withoutCountry else fixed
        val cleaned = cleanRawString(candidate)
        if (cleaned.length !in 3..45 || cleaned.none { it.isLetter() }) return null
        if (cleaned.lowercase(Locale.ROOT) in METADATA_KEYS || cleaned.lowercase(Locale.ROOT) in setOf("locations", "profile_based_in")) {
            return null
        }
        return formatDisplayTopic(cleaned, emptySet())
    }

    fun cleanRawString(input: String): String {
        var s = input
            .replace('’', '\'')
            .replace('‘', '\'')
            .replace('“', ' ')
            .replace('”', ' ')
            .replace('—', ' ')
            .replace('–', ' ')
            .trim()

        while (s.startsWith("#") || s.startsWith("@")) {
            s = s.substring(1).trim()
        }

        val sb = StringBuilder()
        for (ch in s) {
            when {
                ch.isLetterOrDigit() || ch == ' ' || ch == '\'' || ch == '&' -> sb.append(ch)
                ch == '-' || ch == '_' || ch == '.' || ch == '/' || ch == ',' || ch == ';' || ch == ':' || ch == '(' || ch == ')' -> sb.append(' ')
            }
        }

        return sb.toString()
            .replace(WHITESPACE_REGEX, " ")
            .trim(' ', '\'', '&', '-')
    }

    private fun hasNonLatinLetters(text: String): Boolean {
        return text.any { ch -> ch.isLetter() && ch.code > 591 }
    }

    private fun isUrlOrEmail(text: String): Boolean {
        val lower = text.trim().lowercase(Locale.ROOT)
        if (lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            lower.startsWith("www.") ||
            lower.contains("://")
        ) {
            return true
        }
        if (EMAIL_REGEX.containsMatchIn(lower)) {
            return true
        }
        return false
    }

    fun isTechnicalNoise(text: String): Boolean {
        val lower = text.trim().lowercase(Locale.ROOT)
        if (lower in METADATA_KEYS) return true
        if (TECHNICAL_NOISE_PHRASES.any { lower.contains(it) }) return true
        if (TECHNICAL_NOISE_TOKENS_REGEX.containsMatchIn(lower)) return true
        return false
    }

    private fun isValidTopicLength(text: String, originalAcronyms: Set<String>): Boolean {
        if (text.length in 3..45) return true
        if (text.length == 2) {
            val lower = text.lowercase(Locale.ROOT)
            return (lower in KNOWN_SHORT_ACRONYMS || lower in originalAcronyms) &&
                    lower !in UNIVERSAL_STOPWORDS &&
                    lower !in NEUTRAL_CONNECTORS &&
                    lower !in LEGAL_ENTITY_SUFFIXES
        }
        return false
    }

    private fun detectOriginalAcronyms(rawText: String): Set<String> {
        val words = rawText
            .replace(NON_ALNUM_SPACE_REGEX, " ")
            .split(WHITESPACE_REGEX)
            .filter { it.isNotBlank() }

        val hasLongAllCapsWords = words.any { w -> w.length >= 4 && w.all { !it.isLetter() || it.isUpperCase() } }

        val acronyms = mutableSetOf<String>()
        for (w in words) {
            val lower = w.lowercase(Locale.ROOT)
            if (lower in NEUTRAL_CONNECTORS) continue
            if (lower in KNOWN_SHORT_ACRONYMS) {
                acronyms.add(lower)
            } else if (w.length in 2..3 && w.all { it.isLetter() && it.isUpperCase() } && !hasLongAllCapsWords) {
                acronyms.add(lower)
            }
        }
        return acronyms
    }

    private fun formatDisplayTopic(input: String, originalAcronyms: Set<String>): String {
        return input.split(' ')
            .filter { it.isNotBlank() }
            .joinToString(" ") { word ->
                val lower = word.lowercase(Locale.ROOT)
                val isVowellessAcronym = lower.length in 2..3 &&
                        lower.all { it.isLetter() } &&
                        lower.none { it in VOWELS }
                val isAlphanumericShortCode = lower.length in 2..3 &&
                        lower.any { it.isLetter() } &&
                        lower.any { it.isDigit() }

                if (lower in originalAcronyms ||
                    lower in KNOWN_SHORT_ACRONYMS ||
                    isVowellessAcronym ||
                    isAlphanumericShortCode
                ) {
                    lower.uppercase(Locale.ROOT)
                } else {
                    lower.replaceFirstChar { ch ->
                        if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
                    }
                }
            }
    }

    private fun applyUppercaseAcronyms(topic: String, acronyms: Set<String>): String {
        if (acronyms.isEmpty()) return topic
        return formatDisplayTopic(topic, acronyms)
    }

    private fun toAccentFreeKey(input: String): String {
        val decomposed = Normalizer.normalize(input, Normalizer.Form.NFD)
            .replace(COMBINING_DIACRITICAL_REGEX, "")
        return decomposed.lowercase(Locale.ROOT)
            .replace(NON_LOWER_ALNUM_SPACE_REGEX, " ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
    }

    fun resolveCanonicalCategory(rawCategory: String): String? {
        val lower = rawCategory.lowercase(Locale.ROOT).trim()
        return when {
            rawCategory == CATEGORY_MACRO_INTEREST || lower == "macro-interesse" -> CATEGORY_MACRO_INTEREST
            rawCategory == CATEGORY_SAVED_COLLECTION || lower == "collezione salvata" -> CATEGORY_SAVED_COLLECTION
            rawCategory == CATEGORY_SAVED_HASHTAG || lower == "hashtag salvato" -> CATEGORY_SAVED_HASHTAG
            rawCategory == CATEGORY_INTERESTED_HASHTAG || lower == "hashtag interesse" -> CATEGORY_INTERESTED_HASHTAG
            rawCategory == CATEGORY_LIKED_HASHTAG || lower == "hashtag piaciuto" -> CATEGORY_LIKED_HASHTAG
            rawCategory == CATEGORY_LIKED_CREATOR || lower == "creator piaciuto" -> CATEGORY_LIKED_CREATOR
            rawCategory == CATEGORY_RICERCA || lower == "word_or_phrase_searches" || lower == "ricerca" -> CATEGORY_RICERCA
            rawCategory == CATEGORY_PROFILO_CERCATO || lower == "profile_searches" || lower == "profilo cercato" -> CATEGORY_PROFILO_CERCATO
            rawCategory == CATEGORY_POST_SALVATO || lower == "saved_posts" || lower == "post salvato" -> CATEGORY_POST_SALVATO
            rawCategory == CATEGORY_LINK_VISITATO || lower.contains("link") -> CATEGORY_LINK_VISITATO
            rawCategory == CATEGORY_SECONDARY_LOCATION || lower == "luogo secondario" -> CATEGORY_SECONDARY_LOCATION
            rawCategory == CATEGORY_LOCATION || lower.contains("luogo") || lower.contains("location") || lower.contains("profile_based_in") -> CATEGORY_LOCATION
            rawCategory == CATEGORY_BRAND_VISUALIZZATO || lower == "brand visualizzato" -> CATEGORY_BRAND_VISUALIZZATO
            rawCategory == CATEGORY_BRAND_AFFINE || lower == "brand affine" || lower.contains("advertiser") -> CATEGORY_BRAND_AFFINE
            rawCategory == CATEGORY_BRAND || lower.contains("brand") -> CATEGORY_BRAND_AFFINE
            rawCategory == CATEGORY_ACCOUNT_SEGUITO || lower == "following" || lower == "account seguito" -> CATEGORY_ACCOUNT_SEGUITO
            lower.contains("not_interest") && !lower.contains("interested_or_not_interested") -> null
            lower.contains("hide_stor") || lower.contains("suggest") || lower.contains("favorit") || lower.contains("see_less") -> null
            else -> CATEGORY_HASHTAG
        }
    }

    fun getCategoryDefaultWeight(category: String): Int = when (category) {
        CATEGORY_SAVED_COLLECTION -> 12
        CATEGORY_RICERCA,
        CATEGORY_PROFILO_CERCATO,
        CATEGORY_POST_SALVATO,
        CATEGORY_LINK_VISITATO -> 5

        CATEGORY_MACRO_INTEREST,
        CATEGORY_SAVED_HASHTAG -> 4

        CATEGORY_INTERESTED_HASHTAG -> 3

        CATEGORY_HASHTAG,
        CATEGORY_LIKED_HASHTAG,
        CATEGORY_LIKED_CREATOR,
        CATEGORY_BRAND_VISUALIZZATO -> 2

        CATEGORY_BRAND_AFFINE,
        CATEGORY_BRAND,
        CATEGORY_ACCOUNT_SEGUITO -> 1

        CATEGORY_LOCATION, CATEGORY_SECONDARY_LOCATION -> 2
        else -> 1
    }

    private fun normalizeEpochSec(timestamp: Long?): Long? {
        if (timestamp == null || timestamp <= 0L) return null
        return if (timestamp > 10_000_000_000L) timestamp / 1000L else timestamp
    }

    /**
     * Converte un timestamp epoch (in secondi o millisecondi) in un indice mensile discreto (blocchi da 30 giorni)
     * per calcolare la consistenza temporale (`distinctMonths`) senza allocazioni di `Calendar`.
     */
    private fun toMonthBucket(timestamp: Long?): Int? {
        val seconds = normalizeEpochSec(timestamp) ?: return null
        return (seconds / 2_592_000L).toInt()
    }

    /**
     * Corregge il problema di Mojibake presente negli export JSON di Meta/Instagram.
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

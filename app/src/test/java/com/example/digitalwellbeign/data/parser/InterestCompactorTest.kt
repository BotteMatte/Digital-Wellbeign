package com.example.digitalwellbeign.data.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class InterestCompactorTest {

    private val compactor = InterestCompactor()
    private val parser = GdprZipParser(compactor)

    private data class SimulatedAdPost(
        val owner: String,
        val hashtags: List<String>
    )

    @Test
    fun testLevel1_universalBlacklistAndCorporateCleaning() {
        val stopwords = listOf(
            "fyp", "#perte", "foryou", "foryoupage", "#viral", "trending", "reels", "reel",
            "#adv", "ad", "sponsored", "#instagood", "photooftheday", "explore", "follow",
            "like", "instagram", "video", "post", "posts", "new", "love", "life", "daily",
            "official", "italia", "italy", "world", "media", "shop", "store", "online",
            "promo", "offer", "sale", "news", "blog", "tips", "best", "top", "free", "link", "bio"
        )
        for (sw in stopwords) {
            assertNull("Expected stopword '$sw' to be filtered out", compactor.normalizeSingleTopic(sw))
        }

        val technicalNoise = listOf(
            "Facebook access (Android)",
            "android",
            "iOS",
            "Wi-Fi",
            "Dispositivo mobile",
            "Impostazioni",
            "Centro assistenza Instagram",
            "https://www.instagram.com/p/C812345/",
            "www.google.com",
            "info@company.com",
            "123456789",
            "ab",
            "Questo è un titolo estremamente lungo che supera il limite massimo di quarantacinque caratteri"
        )
        for (noise in technicalNoise) {
            assertNull("Expected technical noise '$noise' to be filtered out", compactor.normalizeSingleTopic(noise))
        }

        assertEquals(
            "Lavazza",
            compactor.normalizeSingleTopic("Lavazza S.p.A.", InterestCompactor.CATEGORY_BRAND_AFFINE)
        )
        assertEquals(
            "Nintendo",
            compactor.normalizeSingleTopic("Nintendo Co., Ltd.", InterestCompactor.CATEGORY_BRAND_AFFINE)
        )
        assertNull(
            compactor.normalizeSingleTopic("Media Marketing Global S.R.L.", InterestCompactor.CATEGORY_BRAND_AFFINE)
        )
        assertNull(
            compactor.normalizeSingleTopic("Digital Consulting Solutions LLC", InterestCompactor.CATEGORY_BRAND_AFFINE)
        )
        assertNull(
            compactor.normalizeSingleTopic("株式会社ソニー", InterestCompactor.CATEGORY_BRAND_AFFINE)
        )

        assertEquals(
            "Lavazza",
            compactor.normalizeSingleTopic("Home | Lavazza.it", InterestCompactor.CATEGORY_LINK_VISITATO)
        )
        assertNull(
            compactor.normalizeSingleTopic("Accedi — Instagram", InterestCompactor.CATEGORY_LINK_VISITATO)
        )
    }

    @Test
    fun testLevel2_suffixStrippingPrefixSuffixAndJaroWinklerClustering() {
        assertEquals("magene", compactor.computeClusterKey("magene500"))
        assertEquals("gamer", compactor.computeClusterKey("gamer2025"))
        assertEquals("coffee", compactor.computeClusterKey("#coffeelover"))
        assertEquals("coffee", compactor.computeClusterKey("#coffeelife"))
        assertEquals("coffee", compactor.computeClusterKey("#coffeegram"))
        assertEquals("mtb", compactor.computeClusterKey("#mtblife"))
        assertEquals("mtb", compactor.computeClusterKey("#mtblove"))

        assertTrue(compactor.jaroWinklerSimilarity("cooking", "cookings") >= 0.90)
        assertTrue(compactor.jaroWinklerSimilarity("ricetta", "ricette") >= 0.90)
        assertFalse(compactor.jaroWinklerSimilarity("cooking", "gaming") >= 0.90)

        val rawItems = listOf(
            RawInterestItem(InterestCompactor.CATEGORY_HASHTAG, "#cycling"),
            RawInterestItem(InterestCompactor.CATEGORY_HASHTAG, "#roadcycling"),
            RawInterestItem(InterestCompactor.CATEGORY_HASHTAG, "#indoorcycling"),
            RawInterestItem(InterestCompactor.CATEGORY_HASHTAG, "#fotografia"),
            RawInterestItem(InterestCompactor.CATEGORY_HASHTAG, "#fotografiadigitale"),
            RawInterestItem(InterestCompactor.CATEGORY_HASHTAG, "#cooking"),
            RawInterestItem(InterestCompactor.CATEGORY_HASHTAG, "#homecooking"),
            RawInterestItem(InterestCompactor.CATEGORY_HASHTAG, "#cookings"),
            RawInterestItem(InterestCompactor.CATEGORY_HASHTAG, "#ricetta"),
            RawInterestItem(InterestCompactor.CATEGORY_HASHTAG, "#ricette"),
            RawInterestItem(InterestCompactor.CATEGORY_HASHTAG, "MTB"),
            RawInterestItem(InterestCompactor.CATEGORY_HASHTAG, "#mtblife"),
            RawInterestItem(InterestCompactor.CATEGORY_RICERCA, "DIY"),
            RawInterestItem(InterestCompactor.CATEGORY_RICERCA, "AI")
        )

        val compacted = compactor.compactAndRank(rawItems, baseTimestamp = 1_700_000_000_000L)
        val topics = compacted.map { it.topic }

        // Verifica collasso di prefissi, suffissi composti (roadcycling/indoorcycling -> Cycling, homecooking -> Cooking) e fuzzy
        assertEquals(1, topics.count { it.contains("Cycling", ignoreCase = true) })
        assertEquals(1, topics.count { it.contains("Fotografia", ignoreCase = true) })
        assertEquals(1, topics.count { it.contains("Cooking", ignoreCase = true) })
        assertEquals(1, topics.count { it.startsWith("Ricett", ignoreCase = true) })
        assertTrue(topics.contains("MTB"))
        assertTrue(topics.contains("DIY"))
        assertTrue(topics.contains("AI"))
        assertTrue(compacted.all { it.category == InterestCompactor.CATEGORY_MACRO_INTEREST })
    }

    @Test
    fun testRealUserScenario_CyclingMacroInterestBeatsSatelliteBrands() {
        // Scenario reale segnalato dall'utente:
        // forte attività su brand satelliti (ekoi, magene, 4endurance) in link, ricerche profilo,
        // post salvati e inserzionisti, mentre #ciclismo / #cycling co-occorrono nei post di tutti e 3!
        val zipBytes = buildSimulatedGdprZip(
            wordSearches = listOf("4endurance", "ciclismo"),
            profileSearches = listOf("ekoi_official", "magene_official", "4endurance_italia"),
            savedPosts = listOf("ekoi_official", "magene500", "4endurance"),
            linkHistory = listOf(
                "Ekoi Cycling Helmets - Home | Ekoi.com",
                "Magene Smart Trainer Cycling | Magene.com",
                "4Endurance Sport Nutrition - Official Store | 4Endurance.it",
                "Strava Cycling App | Strava.com"
            ),
            adPosts = listOf(
                SimulatedAdPost("Ekoi", listOf("#ekoi", "#ciclismo", "#cycling", "#roadcycling", "#fyp")),
                SimulatedAdPost("Magene", listOf("#magene", "#magenet500", "#wearemageneus", "#ciclismo", "#indoorcycling", "#perte")),
                SimulatedAdPost("4Endurance", listOf("#4endurance", "#beyourownboss", "#ciclismo", "#cycling", "#mtblife", "#adv")),
                SimulatedAdPost("4Endurance", listOf("#4endurance", "#beyourownboss", "#ciclismo")),
                SimulatedAdPost("4Endurance", listOf("#4endurance", "#beyourownboss")),
                SimulatedAdPost("Amflow Store", listOf("#amflow", "#mtb")),
                SimulatedAdPost("Amflow Store", listOf("#amflow", "#mtb")),
                SimulatedAdPost("Rapha", listOf("#rapha", "#ciclismo", "#cycling", "#gravelcycling"))
            ),
            advertisers = listOf(
                "Ekoi S.A.S.",
                "Magene Inc.",
                "4Endurance S.r.l.",
                "Rapha Racing Ltd",
                "Media Marketing Global S.R.L."
            ),
            following = listOf("ekoi_official", "magene_official", "4endurance"),
            locations = listOf("Bologna", "Firenze"),
            profileBasedIn = "Bologna, Italy"
        )

        val result = parser.parseInterestsFromStream(ByteArrayInputStream(zipBytes))
        val macroInterests = result.filter { it.category == InterestCompactor.CATEGORY_MACRO_INTEREST }
        val locations = result.filter { it.category == InterestCompactor.CATEGORY_LOCATION }
        val secondaryLocations = result.filter { it.category == InterestCompactor.CATEGORY_SECONDARY_LOCATION }

        // 1. I macro-interessi Ciclismo e Cycling devono essere al 1° e 2° posto assoluto!
        val top2 = macroInterests.take(2).map { it.topic }
        assertTrue("Expected Ciclismo in top 2, got $top2", top2.contains("Ciclismo"))
        assertTrue("Expected Cycling in top 2, got $top2", top2.contains("Cycling"))

        // 2. I brand satelliti e gli hashtag di campagna aziendale (Ekoi, Magene, Wearemageneus, 4Endurance, Rapha, Amflow)
        //    NON devono inquinare i macro-interessi!
        assertTrue(macroInterests.none { it.topic.contains("Ekoi", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.contains("Magene", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.contains("Wearemageneus", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.contains("4endurance", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.contains("Rapha", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.contains("Amflow", ignoreCase = true) })

        // 3. Uno slogan ripetuto da 1 solo inserzionista (#beyourownboss) non deve mai superare i veri macro-interessi (es. MTB)
        val mtbIdx = macroInterests.indexOfFirst { it.topic == "MTB" }
        val sloganIdx = macroInterests.indexOfFirst { it.topic.equals("Beyourownboss", ignoreCase = true) }
        assertTrue(mtbIdx >= 0)
        assertTrue(sloganIdx == -1 || mtbIdx < sloganIdx)

        // 3. I composti #roadcycling, #indoorcycling, #gravelcycling sono confluiti in Cycling
        assertEquals(1, macroInterests.count { it.topic.contains("Cycling", ignoreCase = true) })

        // 4. Solo Bologna (profile_based_in) in Luogo di Interesse; Firenze in Luogo Secondario
        assertEquals(1, locations.size)
        assertEquals("Bologna", locations[0].topic)
        assertEquals(1, secondaryLocations.size)
        assertEquals("Firenze", secondaryLocations[0].topic)
    }

    @Test
    fun testRealUserNoiseRegression_ExcludesCitiesPromoTagsAndPassiveAdvertiserDesign() {
        // Riproduce esattamente i falsi positivi riscontrati su un archivio GDPR reale:
        // - città geo-targettizzate negli hashtag (#bologna, #rimini, #modena)
        // - hashtag promozionali/stagionali (#blackfriday, #saldi, #sconti) usati da molti brand
        // - inserzionisti passivi con "Design" nel nome
        val zipBytes = buildSimulatedGdprZip(
            profileSearches = listOf("ekoi_official", "magene_official"),
            savedPosts = listOf("ekoi_official", "4endurance"),
            linkHistory = listOf(
                "Ekoi Bike Helmets | Ekoi.com",
                "Magene Bike Trainer | Magene.com"
            ),
            adPosts = listOf(
                SimulatedAdPost("Ekoi", listOf("#ekoi", "#bike", "#ciclismo", "#blackfriday", "#rimini", "#bologna")),
                SimulatedAdPost("Magene", listOf("#magene", "#bike", "#ciclismo", "#blackfriday", "#modena")),
                SimulatedAdPost("4Endurance", listOf("#4endurance", "#bike", "#ciclismo", "#blackfriday", "#saldi", "#bologna")),
                SimulatedAdPost("Concessionaria Emilia", listOf("#bologna", "#rimini", "#modena", "#blackfriday", "#offerte")),
                SimulatedAdPost("Arredo Store", listOf("#rimini", "#modena", "#blackfriday", "#sconti"))
            ),
            advertisers = listOf(
                "Alpha Design S.r.l.",
                "Beta Design Group",
                "Gamma Design Italia",
                "Delta Design Solutions",
                "Ekoi S.A.S.",
                "Magene Inc.",
                "4Endurance S.r.l."
            ),
            locations = listOf("Bologna", "Rimini", "Modena"),
            profileBasedIn = "Rimini, Italy"
        )

        val result = parser.parseInterestsFromStream(ByteArrayInputStream(zipBytes))
        val macroInterests = result.filter { it.category == InterestCompactor.CATEGORY_MACRO_INTEREST }
        val locations = result.filter { it.category == InterestCompactor.CATEGORY_LOCATION }
        val secondaryLocations = result.filter { it.category == InterestCompactor.CATEGORY_SECONDARY_LOCATION }

        // 1. I veri macro-interessi Bike e Ciclismo devono essere al 1° e 2° posto!
        val top2 = macroInterests.take(2).map { it.topic }
        assertTrue("Expected Bike in top 2, got $top2", top2.contains("Bike"))
        assertTrue("Expected Ciclismo in top 2, got $top2", top2.contains("Ciclismo"))

        // 2. Città (Bologna, Rimini, Modena), promo stagionali (Blackfriday, Saldi, Sconti, Offerte)
        //    e parole da inserzionisti passivi (Design) NON devono mai comparire nei Macro-Interessi!
        assertTrue(macroInterests.none { it.topic.equals("Design", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.equals("Bologna", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.equals("Rimini", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.equals("Modena", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.equals("Blackfriday", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.equals("Saldi", ignoreCase = true) })

        // 3. Rimini (profile_based_in) è l'unica città attiva; Bologna e Modena restano in Luogo Secondario
        assertEquals(1, locations.size)
        assertEquals("Rimini", locations.first().topic)
        assertEquals(2, secondaryLocations.size)
        assertTrue(secondaryLocations.any { it.topic == "Bologna" })
        assertTrue(secondaryLocations.any { it.topic == "Modena" })
    }

    @Test
    fun testLongTimespanZip_ActiveInterestsBeatFloodOfPassiveAdsAndHierarchicalCities() {
        // Simula uno ZIP su lungo periodo (1+ anni) invaso da centinaia di annunci passivi skippabili
        // (interiordesign, supplychain, innovazione, calendarioavvento, pubblicità, amazon, città locali)
        // contro segnali attivi reali dell'utente (cycling).
        val passiveFloodAds = (1..12).map { idx ->
            SimulatedAdPost(
                owner = "PassiveCorp$idx",
                hashtags = listOf(
                    "#interiordesign", "#supplychain", "#innovazione",
                    "#calendarioavvento", "#pubblicità", "#amazon",
                    "#bologna", "#rimini", "#modena", "#cesena"
                )
            )
        }
        val activeCyclingAds = listOf(
            SimulatedAdPost("Ekoi", listOf("#ekoi", "#cycling", "#ciclismo")),
            SimulatedAdPost("Magene", listOf("#magene", "#cycling", "#ciclismo")),
            // Hashtag oscuri da 1 singolo inserzionista passivo mai cliccato (devono essere eliminati dal Confidence Gate!)
            SimulatedAdPost("WatchBrand", listOf("#yourenextwatch", "#riccione", "#milano")),
            SimulatedAdPost("WineBrand", listOf("#beaucastel", "#familleperrin"))
        )

        val zipBytes = buildSimulatedGdprZip(
            profileSearches = listOf("ekoi_official"),
            savedPosts = listOf("ekoi_official", "magene_official"),
            linkHistory = listOf(
                "Ekoi Cycling Gear | Ekoi.com",
                "Magene Cycling Computer | Magene.com"
            ),
            adPosts = passiveFloodAds + activeCyclingAds,
            advertisers = (1..12).map { "PassiveCorp$it S.r.l." } + listOf("Ekoi S.A.S.", "Magene Inc."),
            following = listOf("ekoi_official", "magene_official"),
            locations = listOf(
                "Bologna, Emilia-Romagna, Italy",
                "Rimini, Emilia-Romagna, Italy",
                "Modena, Emilia-Romagna, Italy",
                "Cesena, Emilia-Romagna, Italy"
            ),
            profileBasedIn = "Rimini, Emilia-Romagna, Italy"
        )

        val result = parser.parseInterestsFromStream(ByteArrayInputStream(zipBytes))
        val macroInterests = result.filter { it.category == InterestCompactor.CATEGORY_MACRO_INTEREST }
        val locations = result.filter { it.category == InterestCompactor.CATEGORY_LOCATION }
        val secondaryLocations = result.filter { it.category == InterestCompactor.CATEGORY_SECONDARY_LOCATION }

        // 1. Nonostante 12 inserzionisti passivi diversi su interiordesign/supplychain/innovazione,
        //    i veri interessi attivi (Cycling e Ciclismo) devono dominare al 1° e 2° posto!
        val top2 = macroInterests.take(2).map { it.topic }
        assertTrue("Expected Cycling in top 2, got $top2", top2.contains("Cycling"))
        assertTrue("Expected Ciclismo in top 2, got $top2", top2.contains("Ciclismo"))

        // 2. Città gerarchiche (Bologna, Rimini, Modena, Cesena), promo stagionali (Calendarioavvento),
        //    termini pubblicitari (Pubblicità) e mega-piattaforme (Amazon) completamente esclusi dai Macro-Interessi!
        assertTrue(macroInterests.none { it.topic.equals("Bologna", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.equals("Rimini", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.equals("Modena", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.equals("Cesena", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.equals("Calendarioavvento", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.equals("Pubblicità", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.equals("Amazon", ignoreCase = true) })
        // Anche città non presenti in locations_of_interest.json (Riccione, Milano) e hashtag oscuri passivi
        // (Yourenextwatch, Beaucastel, Familleperrin) devono essere filtrati via!
        assertTrue(macroInterests.none { it.topic.equals("Riccione", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.equals("Milano", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.equals("Yourenextwatch", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.equals("Beaucastel", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.equals("Familleperrin", ignoreCase = true) })

        // 3. Rimini (profile_based_in) è l'unica città attiva; le altre sono salvate come Luogo Secondario
        assertEquals(1, locations.size)
        assertEquals("Rimini", locations.first().topic)
        assertTrue(secondaryLocations.any { it.topic == "Bologna" })
        assertTrue(locations.size + secondaryLocations.size <= InterestCompactor.MAX_LOCATIONS)
    }

    @Test
    fun testMultiUserProfile_FoodAndCoffeeDomain() {
        val zipBytes = buildSimulatedGdprZip(
            wordSearches = listOf("ricetta carbonara", "cucina"),
            profileSearches = listOf("giallozafferano_official", "lavazza_official"),
            savedPosts = listOf("giallozafferano", "bialetti_official"),
            linkHistory = listOf(
                "Home | Lavazza.it",
                "Bialetti Coffee Makers | Bialetti.com",
                "Illy Specialty Coffee - Official Store | Illy.it",
                "Accedi — Instagram",
                "Centro assistenza Instagram"
            ),
            adPosts = listOf(
                SimulatedAdPost("Lavazza Official", listOf("#lavazza", "#coffeelover", "#specialtycoffee", "#fyp")),
                SimulatedAdPost("Bialetti", listOf("#bialetti", "#coffeelife", "#coffeegram", "#perte")),
                SimulatedAdPost("Illy", listOf("#illy", "#coffee", "#cucina", "#adv")),
                SimulatedAdPost("GialloZafferano", listOf("#giallozafferano", "#cucina", "#ricetta", "#ricette", "#homecooking", "#cooking"))
            ),
            advertisers = listOf(
                "Lavazza S.p.A.",
                "Bialetti Industrie S.p.A.",
                "Illy Group S.p.A.",
                "GialloZafferano S.r.l.",
                "Digital Consulting Agency LLC",
                "株式会社フード"
            ),
            following = listOf("lavazza_italia", "bialetti_official", "giallozafferano"),
            locations = listOf("Napoli", "Roma"),
            profileBasedIn = "Napoli, Italy"
        )

        val result = parser.parseInterestsFromStream(ByteArrayInputStream(zipBytes))
        val macroInterests = result.filter { it.category == InterestCompactor.CATEGORY_MACRO_INTEREST }

        // 1. Coffee e Cucina devono essere nei primissimi posti grazie alla propagazione da Lavazza/Bialetti/Illy/GialloZafferano
        val top3 = macroInterests.take(3).map { it.topic }
        assertTrue("Expected Coffee in top 3, got $top3", top3.contains("Coffee"))
        assertTrue("Expected Cucina in top 3, got $top3", top3.contains("Cucina"))

        // 2. I brand puri (Lavazza, Bialetti, Illy, GialloZafferano) sono stati soppressi dai macro-interessi
        assertTrue(macroInterests.none { it.topic.equals("Lavazza", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.equals("Bialetti", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.equals("Illy", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.equals("Giallozafferano", ignoreCase = true) })

        // 3. Varianti collassate e rumore eliminato
        assertEquals(1, macroInterests.count { it.topic.contains("Coffee", ignoreCase = true) })
        assertEquals(1, macroInterests.count { it.topic.contains("Cooking", ignoreCase = true) })
        assertEquals(1, macroInterests.count { it.topic in listOf("Ricetta", "Ricette") })
        assertTrue(result.none { it.topic.contains("Consulting", ignoreCase = true) })
    }

    @Test
    fun testMultiUserProfile_GamingPhotographyAndTopKLimits() {
        // 35 hashtag tematici distinti extra per verificare il taglio MAX_MACRO_INTERESTS = 20
        val extraTopics = (0 until 35).map { idx ->
            val c1 = ('a'.code + (idx / 10)).toChar()
            val c2 = ('a'.code + (idx % 10)).toChar()
            val c3 = ('k'.code + (idx % 10)).toChar()
            "#${c1}${c2}${c3}hobby"
        }
        val manyLocations = listOf(
            "Milano", "Torino", "Verona", "Venezia", "Genova", "Trento", "Firenze", "Roma"
        )

        val zipBytes = buildSimulatedGdprZip(
            wordSearches = listOf("gaming", "fotografia") + extraTopics.map { it.removePrefix("#") },
            profileSearches = listOf("nintendo_italia", "razer_official", "nikon_official"),
            savedPosts = listOf("nintendo_official", "nikon_official"),
            linkHistory = listOf(
                "Home — Nintendo Gaming Store | Nintendo.it",
                "Razer Gaming Gear | Razer.com",
                "Logitech Gaming Mice | Logitech.com",
                "Nikon Z8 Fotografia Mirrorless | Nikon.com"
            ),
            adPosts = listOf(
                SimulatedAdPost("Nintendo Italia", listOf("#nintendo", "#gaming", "#pcgaming", "#retrogaming", "#trending")),
                SimulatedAdPost("Razer", listOf("#razer", "#gaming", "#gamer2025", "#sponsored")),
                SimulatedAdPost("Logitech", listOf("#logitech", "#gaming", "#gamerlife")),
                SimulatedAdPost("Nikon", listOf("#nikon", "#fotografia", "#fotografiadigitale")),
                SimulatedAdPost("Sony", listOf("#sony", "#fotografia"))
            ),
            advertisers = listOf(
                "Nintendo Co., Ltd.",
                "Razer Inc.",
                "Logitech S.A.",
                "Nikon GmbH",
                "Sony Group Corp.",
                "AdTech Solutions Inc."
            ),
            following = listOf("nintendo_fans", "razer_official", "nikon_photography"),
            locations = manyLocations,
            profileBasedIn = "Milano, Italia"
        )

        val result = parser.parseInterestsFromStream(ByteArrayInputStream(zipBytes))
        val macroInterests = result.filter { it.category == InterestCompactor.CATEGORY_MACRO_INTEREST }
        val locations = result.filter { it.category == InterestCompactor.CATEGORY_LOCATION }
        val secondaryLocations = result.filter { it.category == InterestCompactor.CATEGORY_SECONDARY_LOCATION }

        // 1. Taglio Top-K: max 15 Macro-Interessi + 1 primaria + secondarie fino a MAX_LOCATIONS (5)
        assertEquals(InterestCompactor.MAX_MACRO_INTERESTS, macroInterests.size)
        assertEquals(15, macroInterests.size)
        assertEquals(1, locations.size)
        assertEquals("Milano", locations.first().topic)
        assertEquals(InterestCompactor.MAX_LOCATIONS, locations.size + secondaryLocations.size)

        // 2. Gaming e Fotografia ai primi posti assoluti
        val top2 = macroInterests.take(2).map { it.topic }
        assertTrue("Expected Gaming in top 2, got $top2", top2.contains("Gaming"))
        assertTrue("Expected Fotografia in top 2, got $top2", top2.contains("Fotografia"))

        // 3. Brand (Nintendo, Razer, Logitech, Nikon, Sony) soppressi
        assertTrue(macroInterests.none { it.topic.equals("Nintendo", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.equals("Razer", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.equals("Logitech", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.equals("Nikon", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.equals("Sony", ignoreCase = true) })

        // 4. Composti collassati (#pcgaming/#retrogaming -> Gaming, #fotografiadigitale -> Fotografia)
        assertEquals(1, macroInterests.count { it.topic.contains("Gaming", ignoreCase = true) })
        assertEquals(1, macroInterests.count { it.topic.contains("Fotografia", ignoreCase = true) })

        // 5. extractedAt strettamente decrescente su tutta la lista
        for (i in 0 until result.size - 1) {
            assertTrue(result[i].extractedAt > result[i + 1].extractedAt)
        }
    }

    @Test
    fun testSparseZipFallback_NeverReturnsEmptyWhenOnlyLinksAndAdvertisersExist() {
        val zipBytes = buildSimulatedGdprZip(
            linkHistory = listOf(
                "Guida Trekking Dolomiti | Ferrino.it",
                "Scarpe Trekking Montagna | Salewa.com"
            ),
            advertisers = listOf("Ferrino S.p.A.", "Salewa GmbH")
        )

        val result = parser.parseInterestsFromStream(ByteArrayInputStream(zipBytes))
        assertTrue("Expected non-empty fallback result for sparse ZIP", result.isNotEmpty())
        assertTrue(result.any { it.topic.equals("Trekking", ignoreCase = true) })
    }

    @Test
    fun testMeta2026Format_SavedCollectionsNestedInterestedAndLikedPosts() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            // 1. saved_collections.json (Meta 2026: nomi collezioni + post annidati)
            zos.putNextEntry(ZipEntry("your_instagram_activity/saved/saved_collections.json"))
            val savedCollectionsJson = """
                [
                    {
                        "label_values": [
                            { "label": "Nome", "value": "lifestyle, travels \u00f0\u009f\u008f\u009e\u00ef\u00b8\u008f" },
                            { "label": "Tipo", "value": "Predefinito" },
                            {
                                "dict": [
                                    {
                                        "dict": [
                                            { "title": "Hashtag", "dict": [{ "dict": [{ "label": "Nome", "value": "travel" }] }] },
                                            { "title": "Titolare", "dict": [{ "dict": [{ "label": "Nome", "value": "CreatorOne" }] }] }
                                        ]
                                    }
                                ],
                                "title": ""
                            }
                        ]
                    },
                    {
                        "label_values": [
                            { "label": "Nome", "value": "ricette" }
                        ]
                    },
                    {
                        "label_values": [
                            { "label": "Nome", "value": "Padova " }
                        ]
                    }
                ]
            """.trimIndent()
            zos.write(savedCollectionsJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            // 2. saved_posts.json (Meta 2026: label_values con Hashtag + Titolare)
            zos.putNextEntry(ZipEntry("your_instagram_activity/saved/saved_posts.json"))
            val savedPostsJson = """
                [
                    {
                        "label_values": [
                            { "title": "Hashtag", "dict": [{ "dict": [{ "label": "Nome", "value": "bookstagram" }, { "label": "Nome", "value": "booktok" }, { "label": "Nome", "value": "fyp" }] }] },
                            { "title": "Titolare", "dict": [{ "dict": [{ "label": "Nome", "value": "BookCreator1" }] }] }
                        ]
                    },
                    {
                        "label_values": [
                            { "title": "Hashtag", "dict": [{ "dict": [{ "label": "Nome", "value": "bookrecommendations" }, { "label": "Nome", "value": "bookrecs" }] }] },
                            { "title": "Titolare", "dict": [{ "dict": [{ "label": "Nome", "value": "BookCreator2" }] }] }
                        ]
                    }
                ]
            """.trimIndent()
            zos.write(savedPostsJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            // 3. posts_you're_interested_or_not_interested_in.json (Meta 2026: Contenuti multimediali + Feedback Vedi altro/Vedi meno)
            zos.putNextEntry(ZipEntry("ads_information/ads_and_topics/posts_you're_interested_or_not_interested_in.json"))
            val interestedJson = """
                [
                    {
                        "label_values": [
                            { "label": "Feedback", "value": "Vedi altro" },
                            {
                                "title": "Contenuti multimediali",
                                "dict": [
                                    {
                                        "dict": [
                                            { "title": "Hashtag", "dict": [{ "dict": [{ "label": "Nome", "value": "travel" }, { "label": "Nome", "value": "bookstagram" }] }] },
                                            { "title": "Titolare", "dict": [{ "dict": [{ "label": "Nome", "value": "TravelCreator3" }] }] }
                                        ]
                                    }
                                ]
                            }
                        ]
                    },
                    {
                        "label_values": [
                            { "label": "Feedback", "value": "Vedi meno" },
                            {
                                "title": "Contenuti multimediali",
                                "dict": [
                                    {
                                        "dict": [
                                            { "title": "Hashtag", "dict": [{ "dict": [{ "label": "Nome", "value": "crypto" }] }] },
                                            { "title": "Titolare", "dict": [{ "dict": [{ "label": "Nome", "value": "CryptoSpam" }] }] }
                                        ]
                                    }
                                ]
                            }
                        ]
                    }
                ]
            """.trimIndent()
            zos.write(interestedJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            // 4. liked_posts.json (Meta 2026 streaming)
            zos.putNextEntry(ZipEntry("your_instagram_activity/likes/liked_posts.json"))
            val likedPostsJson = """
                [
                    {
                        "label_values": [
                            { "title": "Hashtag", "dict": [{ "dict": [{ "label": "Nome", "value": "booktok" }, { "label": "Nome", "value": "travel" }] }] },
                            { "title": "Titolare", "dict": [{ "dict": [{ "label": "Nome", "value": "LikedCreator4" }] }] }
                        ]
                    }
                ]
            """.trimIndent()
            zos.write(likedPostsJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            // 5. profile_based_in.json (Meta 2026: Città / Area)
            zos.putNextEntry(ZipEntry("personal_information/information_about_you/profile_based_in.json"))
            val profileBasedInJson = """
                {
                    "label_values": [
                        {
                            "label": "Luogo",
                            "dict": [
                                { "label": "Paese", "value": "Italy" },
                                { "label": "Area", "value": "Emilia-Romagna" },
                                { "label": "Citt\u00c3\u00a0", "value": "San Mauro Pascoli" }
                            ]
                        }
                    ]
                }
            """.trimIndent()
            zos.write(profileBasedInJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }

        val result = parser.parseInterestsFromStream(ByteArrayInputStream(out.toByteArray()))
        val macroInterests = result.filter { it.category == InterestCompactor.CATEGORY_MACRO_INTEREST }
        val locations = result.filter { it.category == InterestCompactor.CATEGORY_LOCATION }
        val secondaryLocations = result.filter { it.category == InterestCompactor.CATEGORY_SECONDARY_LOCATION }

        // Book (da bookstagram/booktok/bookrecs/bookrecommendations), Travel (da collezione + salvati + Vedi altro + like) e Ricette devono emergere!
        assertTrue("Expected Book in macroInterests: $macroInterests", macroInterests.any { it.topic == "Book" })
        assertTrue("Expected Travel in macroInterests: $macroInterests", macroInterests.any { it.topic == "Travel" })
        assertTrue("Expected Ricette in macroInterests: $macroInterests", macroInterests.any { it.topic == "Ricette" })

        // "Vedi meno" (crypto) e collezione con nome città ("Padova") devono essere esclusi!
        assertTrue(macroInterests.none { it.topic.equals("Crypto", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.equals("Padova", ignoreCase = true) })

        // Città primaria da profile_based_in (Meta 2026) estratta come unica attiva; area salvata come secondaria
        assertEquals(1, locations.size)
        assertEquals("San Mauro Pascoli", locations.first().topic)
        assertTrue(secondaryLocations.any { it.topic == "Emilia Romagna" })
    }

    @Test
    fun testWithoutProfileBasedIn_NoActiveCityButSecondaryCitiesPersisted() {
        val zipBytes = buildSimulatedGdprZip(
            wordSearches = listOf("ciclismo"),
            locations = listOf("Firenze", "Bologna"),
            profileBasedIn = null
        )

        val result = parser.parseInterestsFromStream(ByteArrayInputStream(zipBytes))
        val locations = result.filter { it.category == InterestCompactor.CATEGORY_LOCATION }
        val secondaryLocations = result.filter { it.category == InterestCompactor.CATEGORY_SECONDARY_LOCATION }

        assertTrue("Expected no active Luogo di Interesse without profile_based_in", locations.isEmpty())
        assertEquals(2, secondaryLocations.size)
        assertTrue(secondaryLocations.any { it.topic == "Firenze" })
        assertTrue(secondaryLocations.any { it.topic == "Bologna" })
    }

    @Test
    fun testTemporalConsistencyAndRedundantCoTagSuppression() {
        // Simula:
        // - "Book" presente in 6 mesi distinti (interesse stabile nel tempo!)
        // - "Heatedrivalry" concentrato in 1 singolo mese (hype/spike) con 12 post, sempre accompagnato
        //   dai suoi 3 sotto-tag ridondanti (#ilyarozanov, #shanehollander, #hollanov)
        val rawItems = mutableListOf<RawInterestItem>()
        val coOccurrences = mutableListOf<PostCoOccurrence>()
        val monthSec = 2_592_000L
        val baseTs = 1_750_000_000L

        // 1. Book su 6 mesi distinti (2 post al mese = 12 post totali su 6 mesi)
        for (m in 0 until 6) {
            val ts = baseTs + m * monthSec
            val owner1 = "BookCreatorA_$m"
            val owner2 = "BookCreatorB_$m"
            rawItems.add(RawInterestItem(InterestCompactor.CATEGORY_SAVED_HASHTAG, "#bookstagram", 4, timestampSec = ts))
            rawItems.add(RawInterestItem(InterestCompactor.CATEGORY_POST_SALVATO, owner1, 5, timestampSec = ts))
            coOccurrences.add(PostCoOccurrence(listOf(owner1), listOf("#bookstagram", "#topicA_$m"), timestampSec = ts))

            rawItems.add(RawInterestItem(InterestCompactor.CATEGORY_SAVED_HASHTAG, "#booktok", 4, timestampSec = ts + 3600))
            rawItems.add(RawInterestItem(InterestCompactor.CATEGORY_POST_SALVATO, owner2, 5, timestampSec = ts + 3600))
            coOccurrences.add(PostCoOccurrence(listOf(owner2), listOf("#booktok", "#topicB_$m"), timestampSec = ts + 3600))
        }

        // 2. Heatedrivalry concentrato tutto nello stesso mese (20 post nello stesso mese con 3 personaggi co-occorrenti!)
        for (i in 0 until 20) {
            val ts = baseTs + i * 3600L // stesso mese!
            val owner = "FandomCreator_$i"
            val tags = listOf("#heatedrivalry", "#ilyarozanov", "#shanehollander", "#hollanov")
            tags.forEach { t ->
                rawItems.add(RawInterestItem(InterestCompactor.CATEGORY_SAVED_HASHTAG, t, 4, timestampSec = ts))
            }
            rawItems.add(RawInterestItem(InterestCompactor.CATEGORY_POST_SALVATO, owner, 5, timestampSec = ts))
            coOccurrences.add(PostCoOccurrence(listOf(owner), tags, timestampSec = ts))
        }

        val result = compactor.compactAndRank(rawItems, coOccurrences = coOccurrences)
        val topics = result.map { it.topic }

        // 1. Grazie alla Consistenza Temporale (6 mesi vs 1 mese), Book deve superare Heatedrivalry ed essere #1!
        assertEquals("Book", topics.first())

        // 2. Heatedrivalry resta come 1 voce, ma i 3 sotto-tag ridondanti (P(Heatedrivalry | Child) = 1.0 >= 0.60)
        //    vengono soppressi per non sprecare posti nella Top-15!
        assertTrue(topics.contains("Heatedrivalry"))
        assertTrue(topics.none { it.equals("Ilyarozanov", ignoreCase = true) })
        assertTrue(topics.none { it.equals("Shanehollander", ignoreCase = true) })
        assertTrue(topics.none { it.equals("Hollanov", ignoreCase = true) })
    }

    private fun buildSimulatedGdprZip(
        wordSearches: List<String> = emptyList(),
        profileSearches: List<String> = emptyList(),
        savedPosts: List<String> = emptyList(),
        linkHistory: List<String> = emptyList(),
        adPosts: List<SimulatedAdPost> = emptyList(),
        advertisers: List<String> = emptyList(),
        following: List<String> = emptyList(),
        locations: List<String> = emptyList(),
        profileBasedIn: String? = null
    ): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            if (wordSearches.isNotEmpty()) {
                zos.putNextEntry(ZipEntry("logged_information/recent_searches/word_or_phrase_searches.json"))
                val items = wordSearches.joinToString(",") {
                    """{"string_map_data": {"Search": {"value": "$it", "timestamp": 1718000000}}}"""
                }
                zos.write("""{"searches_keyword": [$items]}""".toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            if (profileSearches.isNotEmpty()) {
                zos.putNextEntry(ZipEntry("logged_information/recent_searches/profile_searches.json"))
                val items = profileSearches.joinToString(",") {
                    """{"title": "$it", "string_map_data": {"Time": {"timestamp": 1718000000}}}"""
                }
                zos.write("""{"searches_user": [$items]}""".toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            if (savedPosts.isNotEmpty()) {
                zos.putNextEntry(ZipEntry("your_instagram_activity/saved/saved_posts.json"))
                val items = savedPosts.joinToString(",") {
                    """{"title": "$it", "string_map_data": {"Saved on": {"href": "https://www.instagram.com/p/123/", "timestamp": 1718000000}}}"""
                }
                zos.write("""{"saved_saved_media": [$items]}""".toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            if (linkHistory.isNotEmpty()) {
                zos.putNextEntry(ZipEntry("logged_information/link_history/link_history.json"))
                val items = linkHistory.joinToString(",") {
                    """{"label_values": [{"label": "Titolo della pagina del sito web che hai visitato", "value": "$it"}]}"""
                }
                zos.write("[$items]".toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            if (adPosts.isNotEmpty()) {
                zos.putNextEntry(ZipEntry("ads_information/ads_and_topics/ads_viewed.json"))
                val postsJson = adPosts.joinToString(",") { post ->
                    val hashtagDict = post.hashtags.joinToString(",") { """{"label": "Nome", "value": "$it"}""" }
                    """
                    {
                        "label_values": [
                            { "title": "Hashtag", "dict": [{ "dict": [$hashtagDict] }] },
                            { "title": "Titolare", "dict": [{ "dict": [{"label": "Nome", "value": "${post.owner}"}] }] }
                        ]
                    }
                    """.trimIndent()
                }
                zos.write("[$postsJson]".toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            if (advertisers.isNotEmpty()) {
                zos.putNextEntry(ZipEntry("ads_information/instagram_ads_and_businesses/advertisers_using_your_activity_or_information.json"))
                val vecItems = advertisers.joinToString(",") { """{"value": "$it"}""" }
                zos.write("""[{"label_values": [{"vec": [$vecItems]}]}]""".toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            if (following.isNotEmpty()) {
                zos.putNextEntry(ZipEntry("connections/followers_and_following/following.json"))
                val items = following.joinToString(",") {
                    """{"title": "$it", "string_list_data": [{"value": "$it", "href": "https://www.instagram.com/$it"}]}"""
                }
                zos.write("""{"relationships_following": [$items]}""".toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            if (locations.isNotEmpty()) {
                zos.putNextEntry(ZipEntry("personal_information/information_about_you/locations_of_interest.json"))
                val locItems = locations.joinToString(",") { """{"value": "$it"}""" }
                zos.write("""{"locations": [$locItems]}""".toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            if (profileBasedIn != null) {
                zos.putNextEntry(ZipEntry("personal_information/information_about_you/profile_based_in.json"))
                zos.write("""{"profile_based_in": [{"value": "$profileBasedIn"}]}""".toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }
}

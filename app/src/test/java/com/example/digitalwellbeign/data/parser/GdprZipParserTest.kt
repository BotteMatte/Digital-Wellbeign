package com.example.digitalwellbeign.data.parser

import android.content.ContentResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class GdprZipParserTest {

    private val dummyResolver = object : ContentResolver(null) {}
    private val parser = GdprZipParser(dummyResolver)

    @Test
    fun testFixMetaEncoding_ascii() {
        assertEquals("Coffee", parser.fixMetaEncoding("Coffee"))
    }

    @Test
    fun testFixMetaEncoding_mojibakeAccents() {
        val mojibake = "Caff\u00c3\u00a8"
        assertEquals("Caffè", parser.fixMetaEncoding(mojibake))
    }

    @Test
    fun testFixMetaEncoding_mojibakeSpecialita() {
        val mojibake = "Specialit\u00c3\u00a0"
        assertEquals("Specialità", parser.fixMetaEncoding(mojibake))
    }

    @Test
    fun testFixMetaEncoding_emptyString() {
        assertEquals("", parser.fixMetaEncoding(""))
    }

    @Test
    fun testFixMetaEncoding_alreadyValidUtf8NonLatin() {
        assertEquals("日本語", parser.fixMetaEncoding("日本語"))
    }

    @Test
    fun testParseInterestsFromStream_streamingAndDeduplication() {
        val zipBytesOut = ByteArrayOutputStream()
        ZipOutputStream(zipBytesOut).use { zos ->
            zos.putNextEntry(ZipEntry("your_instagram_activity/topics/your_topics.json"))
            val yourTopicsJson = """
                {
                    "your_topics": [
                        {
                            "string_map_data": {
                                "Topic": {
                                    "value": "Specialty coffee and coffee culture",
                                    "timestamp": 1718000000
                                }
                            }
                        },
                        {
                            "string_map_data": {
                                "Topic": {
                                    "value": "Interior design",
                                    "timestamp": 1717500000
                                }
                            }
                        }
                    ]
                }
            """.trimIndent()
            zos.write(yourTopicsJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("ads_and_content/ads_interests.json"))
            val adsInterestsJson = """
                {
                    "topics_ads_interests": [
                        {
                            "string_map_data": {
                                "Interest": {
                                    "value": "Caff\u00c3\u00a8 e pasticceria",
                                    "timestamp": 1710000000
                                }
                            }
                        },
                        {
                            "string_map_data": {
                                "Interest": {
                                    "value": "Technology",
                                    "timestamp": 1711000000
                                }
                            }
                        }
                    ]
                }
            """.trimIndent()
            zos.write(adsInterestsJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("recommended_topics.json"))
            val recommendedJson = """
                {
                    "recommended_topics": [
                        "Technology",
                        "Rock music",
                        "technology"
                    ]
                }
            """.trimIndent()
            zos.write(recommendedJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("messages/chats.json"))
            zos.write("""{"messages": [{"text": "Hello"}]}""".toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }

        val zipData = zipBytesOut.toByteArray()
        val result = parser.parseInterestsFromStream(ByteArrayInputStream(zipData))

        val unifiedTopics = result.filter { it.category == GdprZipParser.CATEGORY_MACRO_INTEREST }
        assertEquals(5, unifiedTopics.size)
        assertTrue(unifiedTopics.any { it.topic == "Specialty Coffee And Coffee Culture" })
        assertTrue(unifiedTopics.any { it.topic == "Interior Design" })
        assertTrue(unifiedTopics.any { it.topic == "Caffè E Pasticceria" })
        assertTrue(unifiedTopics.any { it.topic == "Technology" })
        assertTrue(unifiedTopics.any { it.topic == "Rock Music" })

        assertEquals("Technology", unifiedTopics.first().topic)
        assertTrue(result.none { it.category == "chats" })
    }

    @Test
    fun testParseSampleMetaGdprZip() {
        val sampleZip = listOf(
            File("sample_meta_gdpr.zip"),
            File("../sample_meta_gdpr.zip"),
            File("D:/informatica/universita/java/Digital-Wellbeign/sample_meta_gdpr.zip")
        ).firstOrNull { it.exists() }

        if (sampleZip != null) {
            val result = parser.parseInterestsFromStream(sampleZip.inputStream())

            val unifiedInterests = result.filter { it.category == GdprZipParser.CATEGORY_MACRO_INTEREST }
            assertEquals(15, unifiedInterests.size)
            assertTrue(unifiedInterests.any { it.topic == "Mountain Bike" })
            assertTrue(unifiedInterests.any { it.topic == "Ciclismo Su Strada" })
            assertTrue(unifiedInterests.any { it.topic == "Intelligenza Artificiale" })
            assertTrue(unifiedInterests.any { it.topic == "Fotografia Paesaggistica" })
            assertTrue(unifiedInterests.any { it.topic == "Città Da Visitare" })
            assertTrue(unifiedInterests.any { it.topic == "Sviluppo Software" })
            assertTrue(unifiedInterests.any { it.topic == "Cucina Italiana" })
            assertTrue(unifiedInterests.any { it.topic == "Viaggi E Natura" })
            assertTrue(unifiedInterests.any { it.topic.equals("Cinema E Serie TV", ignoreCase = true) })
            assertTrue(unifiedInterests.any { it.topic == "Musica Indie Rock" })
            assertTrue(unifiedInterests.any { it.topic == "E Commerce E Shopping" || it.topic == "E-commerce E Shopping" })
            assertTrue(unifiedInterests.any { it.topic == "Fitness E Benessere" })
            assertTrue(unifiedInterests.any { it.topic == "Gadget E Smartphone" })
            assertTrue(unifiedInterests.any { it.topic == "Scarpe Da Running" })
            assertTrue(unifiedInterests.any { it.topic == "Caffè Di Specialità" })

            assertEquals(15, result.size)
            assertTrue(result.none { it.category.contains("dummy_photo") || it.topic.contains("dummy") })
        }
    }

    @Test
    fun testParseAllRealMetaStructures_MacroInterestsWithCoOccurrence() {
        val zipBytesOut = ByteArrayOutputStream()
        ZipOutputStream(zipBytesOut).use { zos ->
            // 1. word_or_phrase_searches.json (Topic-Native: Ricerca)
            zos.putNextEntry(ZipEntry("logged_information/recent_searches/word_or_phrase_searches.json"))
            val searchesJson = """
                {
                    "searches_keyword": [
                        {
                            "string_map_data": {
                                "Search": {
                                    "value": "cucina giapponese",
                                    "timestamp": 1718000000
                                }
                            }
                        }
                    ]
                }
            """.trimIndent()
            zos.write(searchesJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            // 2. profile_searches.json (Entity-Native: brand)
            zos.putNextEntry(ZipEntry("logged_information/recent_searches/profile_searches.json"))
            val profileSearchesJson = """
                {
                    "searches_user": [
                        {
                            "title": "nikon_official",
                            "string_map_data": { "Time": { "timestamp": 1718000000 } }
                        }
                    ]
                }
            """.trimIndent()
            zos.write(profileSearchesJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            // 3. link_history.json (Entity-Native: link)
            zos.putNextEntry(ZipEntry("logged_information/link_history/link_history.json"))
            val linkHistoryJson = """
                [
                    {
                        "label_values": [
                            {
                                "label": "Titolo della pagina del sito web che hai visitato",
                                "value": "Nikon Z8 Fotografia Mirrorless | Nikon.com"
                            }
                        ]
                    },
                    {
                        "label_values": [
                            {
                                "label": "Titolo della pagina del sito web che hai visitato",
                                "value": "Centro assistenza Instagram"
                            }
                        ]
                    }
                ]
            """.trimIndent()
            zos.write(linkHistoryJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            // 4. ads_viewed.json (Co-occorrenze Titolare <-> Hashtag)
            zos.putNextEntry(ZipEntry("ads_information/ads_and_topics/ads_viewed.json"))
            val adsViewedJson = """
                [
                    {
                        "label_values": [
                            {
                                "title": "Hashtag",
                                "dict": [
                                    {
                                        "dict": [
                                            { "label": "Nome", "value": "#nikon" },
                                            { "label": "Nome", "value": "#fotografia" },
                                            { "label": "Nome", "value": "perte" }
                                        ]
                                    }
                                ]
                            },
                            {
                                "title": "Titolare",
                                "dict": [
                                    {
                                        "dict": [
                                            { "label": "Nome", "value": "Nikon Italia" }
                                        ]
                                    }
                                ]
                            }
                        ]
                    },
                    {
                        "label_values": [
                            {
                                "title": "Hashtag",
                                "dict": [
                                    {
                                        "dict": [
                                            { "label": "Nome", "value": "#fotografia" },
                                            { "label": "Nome", "value": "#fotografiadigitale" }
                                        ]
                                    }
                                ]
                            },
                            {
                                "title": "Titolare",
                                "dict": [
                                    {
                                        "dict": [
                                            { "label": "Nome", "value": "Canon Italia" }
                                        ]
                                    }
                                ]
                            }
                        ]
                    }
                ]
            """.trimIndent()
            zos.write(adsViewedJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            // 5. advertisers_using_your_activity_or_information.json (Entity-Native)
            zos.putNextEntry(ZipEntry("ads_information/instagram_ads_and_businesses/advertisers_using_your_activity_or_information.json"))
            val advertisersJson = """
                [
                    {
                        "label_values": [
                            {
                                "vec": [
                                    { "value": "Nikon GmbH" },
                                    { "value": "Media Marketing Global S.R.L." },
                                    { "value": "Canon Europe B.V." }
                                ]
                            }
                        ]
                    }
                ]
            """.trimIndent()
            zos.write(advertisersJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            // 6. following.json + followers_1.json (followers ignorato)
            zos.putNextEntry(ZipEntry("connections/followers_and_following/following.json"))
            val followingJson = """
                {
                    "relationships_following": [
                        { "title": "nikon_photography" }
                    ]
                }
            """.trimIndent()
            zos.write(followingJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("connections/followers_and_following/followers_1.json"))
            zos.write("""[{"title": "ignored_follower"}]""".toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            // 7. locations_of_interest.json & profile_based_in.json
            zos.putNextEntry(ZipEntry("personal_information/information_about_you/locations_of_interest.json"))
            val locationsJson = """
                {
                    "locations": [
                        { "value": "Firenze" },
                        { "value": "Bologna" }
                    ]
                }
            """.trimIndent()
            zos.write(locationsJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("personal_information/information_about_you/profile_based_in.json"))
            val profileBasedInJson = """
                {
                    "profile_based_in": [
                        { "value": "Bologna, Italy" }
                    ]
                }
            """.trimIndent()
            zos.write(profileBasedInJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            // 8. other_categories_used_to_reach_you.json (ignorato)
            zos.putNextEntry(ZipEntry("ads_information/other_categories_used_to_reach_you.json"))
            val noiseJson = """
                {
                    "categories": [
                        { "value": "Facebook access (Android)" },
                        { "value": "Wi-Fi access" }
                    ]
                }
            """.trimIndent()
            zos.write(noiseJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }

        val result = parser.parseInterestsFromStream(ByteArrayInputStream(zipBytesOut.toByteArray()))
        val macroInterests = result.filter { it.category == GdprZipParser.CATEGORY_MACRO_INTEREST }
        val locations = result.filter { it.category == GdprZipParser.CATEGORY_LOCATION }

        // 1. Fotografia è il Macro-Interesse #1 grazie alla propagazione da Nikon + Canon e co-occorrenza multi-brand!
        assertEquals("Fotografia", macroInterests.first().topic)

        // 2. Nikon e Canon sono brand satelliti: soppressi dall'output dei macro-interessi
        assertTrue(macroInterests.none { it.topic.equals("Nikon", ignoreCase = true) })
        assertTrue(macroInterests.none { it.topic.equals("Canon", ignoreCase = true) })

        // 3. "Cucina Giapponese" da Ricerca è presente tra i macro-interessi
        assertTrue(macroInterests.any { it.topic == "Cucina Giapponese" })

        // 4. Follower, rumore tecnico e agenzie generiche ignorati
        assertTrue(result.none { it.topic.contains("Ignored", ignoreCase = true) })
        assertTrue(result.none { it.topic.contains("Marketing", ignoreCase = true) })
        assertTrue(result.none { it.topic.contains("Wi-Fi", ignoreCase = true) })
        assertTrue(result.none { it.topic.contains("Centro Assistenza", ignoreCase = true) })

        // 5. Luoghi di interesse in fondo con Bologna al 1° posto
        assertEquals(2, locations.size)
        assertEquals("Bologna", locations[0].topic)
        assertEquals("Firenze", locations[1].topic)
    }

    @Test
    fun testDomainAgnosticNormalization() {
        assertEquals("Coffee", parser.normalizeTopic("#coffeelover", "Interesse (Hashtag)"))
        assertEquals("Coffee", parser.normalizeTopic("#coffeelife", "Interesse (Hashtag)"))
        assertEquals("Coffee", parser.normalizeTopic("#coffeegram", "Interesse (Hashtag)"))
        assertEquals("MTB", parser.normalizeTopic("#mtblife", "Interesse (Hashtag)"))
        assertEquals("MTB", parser.normalizeTopic("#mtblove", "Interesse (Hashtag)"))
        assertEquals("Magene", parser.normalizeTopic("magene500", "Interesse (Hashtag)"))
        assertEquals("Gamer", parser.normalizeTopic("gamer2025", "Interesse (Hashtag)"))
        assertEquals("Decathlon", parser.normalizeTopic("Decathlon Italia", "Brand Affine"))

        assertNull(parser.normalizeTopic("perte", "Interesse (Hashtag)"))
        assertNull(parser.normalizeTopic("#adv", "Interesse (Hashtag)"))
        assertNull(parser.normalizeTopic("#fyp", "Interesse (Hashtag)"))
    }
}

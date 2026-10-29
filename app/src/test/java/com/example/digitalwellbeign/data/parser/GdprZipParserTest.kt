package com.example.digitalwellbeign.data.parser

import android.content.ContentResolver
import org.junit.Assert.assertEquals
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
        // "Caff\u00c3\u00a8" is UTF-8 for "Caffè" decoded as ISO-8859-1
        val mojibake = "Caff\u00c3\u00a8"
        assertEquals("Caffè", parser.fixMetaEncoding(mojibake))
    }

    @Test
    fun testFixMetaEncoding_mojibakeSpecialita() {
        // "Specialit\u00c3\u00a0" -> "Specialità"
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
        // Create an in-memory ZIP archive
        val zipBytesOut = ByteArrayOutputStream()
        ZipOutputStream(zipBytesOut).use { zos ->
            // 1. your_topics.json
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

            // 2. ads_interests.json with mojibake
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

            // 3. recommended_topics.json with string list and duplicates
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

            // 4. Irrelevant file - should be ignored
            zos.putNextEntry(ZipEntry("messages/chats.json"))
            zos.write("""{"messages": [{"text": "Hello"}]}""".toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }

        val zipData = zipBytesOut.toByteArray()
        val result = parser.parseInterestsFromStream(ByteArrayInputStream(zipData))

        // Verify categories
        val yourTopics = result.filter { it.category == "your_topics" }
        assertEquals(2, yourTopics.size)
        assertTrue(yourTopics.any { it.topic == "Specialty coffee and coffee culture" })
        assertTrue(yourTopics.any { it.topic == "Interior design" })

        // Verify ads_interests with mojibake fix
        val adsInterests = result.filter { it.category == "ads_interests" }
        assertEquals(2, adsInterests.size)
        assertTrue(adsInterests.any { it.topic == "Caffè e pasticceria" })
        assertTrue(adsInterests.any { it.topic == "Technology" })

        // Verify recommended_topics deduplication
        val recommended = result.filter { it.category == "recommended_topics" }
        assertEquals(2, recommended.size) // "Technology" and "Rock music", duplicate "technology" removed
        assertTrue(recommended.any { it.topic.equals("Technology", ignoreCase = true) })
        assertTrue(recommended.any { it.topic == "Rock music" })

        // Verify irrelevant file was ignored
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

            // Verify your_topics
            val yourTopics = result.filter { it.category == "your_topics" }
            assertEquals(10, yourTopics.size)
            assertTrue(yourTopics.any { it.topic == "Mountain bike" })
            assertTrue(yourTopics.any { it.topic == "Ciclismo su strada" })
            assertTrue(yourTopics.any { it.topic == "Intelligenza artificiale" })
            assertTrue(yourTopics.any { it.topic == "Fotografia paesaggistica" })
            assertTrue(yourTopics.any { it.topic == "Città da visitare" }) // Mojibake decoded properly
            assertTrue(yourTopics.any { it.topic == "Sviluppo software" })
            assertTrue(yourTopics.any { it.topic == "Cucina italiana" })
            assertTrue(yourTopics.any { it.topic == "Viaggi e natura" })
            assertTrue(yourTopics.any { it.topic == "Cinema e serie TV" })
            assertTrue(yourTopics.any { it.topic == "Musica indie rock" })

            // Verify ads_interests
            val adsInterests = result.filter { it.category == "ads_interests" }
            assertEquals(5, adsInterests.size)
            assertTrue(adsInterests.any { it.topic == "E-commerce e shopping" })
            assertTrue(adsInterests.any { it.topic == "Fitness e benessere" })
            assertTrue(adsInterests.any { it.topic == "Gadget e smartphone" })
            assertTrue(adsInterests.any { it.topic == "Scarpe da running" })
            assertTrue(adsInterests.any { it.topic == "Caffè di specialità" }) // Mojibake decoded properly

            // Verify total
            assertEquals(15, result.size)

            // Verify media file is ignored
            assertTrue(result.none { it.category.contains("dummy_photo") || it.topic.contains("dummy") })
        }
    }

    @Test
    fun testParseRealMetaStructures() {
        val zipBytesOut = ByteArrayOutputStream()
        ZipOutputStream(zipBytesOut).use { zos ->
            // 1. word_or_phrase_searches.json
            zos.putNextEntry(ZipEntry("logged_information/recent_searches/word_or_phrase_searches.json"))
            val searchesJson = """
                {
                    "searches_keyword": [
                        {
                            "string_map_data": {
                                "Search": {
                                    "value": "Gravel bike",
                                    "timestamp": 1718000000
                                }
                            }
                        }
                    ]
                }
            """.trimIndent()
            zos.write(searchesJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            // 2. profile_searches.json
            zos.putNextEntry(ZipEntry("logged_information/recent_searches/profile_searches.json"))
            val profileSearchesJson = """
                {
                    "searches_user": [
                        {
                            "title": "tadejpogacar",
                            "string_map_data": { "Time": { "timestamp": 1718000000 } }
                        }
                    ]
                }
            """.trimIndent()
            zos.write(profileSearchesJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            // 3. link_history.json
            zos.putNextEntry(ZipEntry("logged_information/link_history/link_history.json"))
            val linkHistoryJson = """
                [
                    {
                        "label_values": [
                            {
                                "label": "Titolo della pagina del sito web che hai visitato",
                                "value": "Colnago V4Rs Recensione"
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

            // 4. ads_viewed.json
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
                                            { "label": "Nome", "value": "#ciclismo" },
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
                                            { "label": "Nome", "value": "Rapha Racing" }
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

            // 5. advertisers_using_your_activity_or_information.json
            zos.putNextEntry(ZipEntry("ads_information/instagram_ads_and_businesses/advertisers_using_your_activity_or_information.json"))
            val advertisersJson = """
                [
                    {
                        "label_values": [
                            {
                                "vec": [
                                    { "value": "Specialized Bicycles" },
                                    { "value": "Media Marketing Global S.R.L." },
                                    { "value": "Strava" }
                                ]
                            }
                        ]
                    }
                ]
            """.trimIndent()
            zos.write(advertisersJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            // 6. saved_posts.json
            zos.putNextEntry(ZipEntry("your_instagram_activity/saved/saved_posts.json"))
            val savedPostsJson = """
                [
                    { "title": "bikepacking_official" }
                ]
            """.trimIndent()
            zos.write(savedPostsJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            // 7. following.json
            zos.putNextEntry(ZipEntry("connections/followers_and_following/following.json"))
            val followingJson = """
                {
                    "relationships_following": [
                        { "title": "cycling_tips" }
                    ]
                }
            """.trimIndent()
            zos.write(followingJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            // 8. locations_of_interest.json
            zos.putNextEntry(ZipEntry("personal_information/information_about_you/locations_of_interest.json"))
            val locationsJson = """
                {
                    "locations": [
                        { "value": "Bologna" },
                        { "value": "Firenze" }
                    ]
                }
            """.trimIndent()
            zos.write(locationsJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            // 9. other_categories_used_to_reach_you.json (must be completely ignored)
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

        // 1. Ricerca
        val ricerche = result.filter { it.category == "Ricerca" }
        assertEquals(1, ricerche.size)
        assertEquals("Gravel bike", ricerche.first().topic)

        // 2. Profilo Cercato
        val profili = result.filter { it.category == "Profilo Cercato" }
        assertEquals(1, profili.size)
        assertEquals("tadejpogacar", profili.first().topic)

        // 3. Link Visitato (verifying that "Centro assistenza Instagram" was filtered out)
        val linkVisitati = result.filter { it.category == "Link Visitato" }
        assertEquals(1, linkVisitati.size)
        assertEquals("Colnago V4Rs Recensione", linkVisitati.first().topic)

        // 4. Inserzioni: Hashtag (verifying that "#" is cleaned and "perte" is filtered out)
        val hashtags = result.filter { it.category == "Interesse (Hashtag)" }
        assertEquals(1, hashtags.size)
        assertEquals("ciclismo", hashtags.first().topic)

        // 4b. Brand Visualizzato
        val brandVisualizzati = result.filter { it.category == "Brand Visualizzato" }
        assertEquals(1, brandVisualizzati.size)
        assertEquals("Rapha Racing", brandVisualizzati.first().topic)

        // 5. Brand Affine (verifying that SRL agency noise was discarded)
        val brandAffini = result.filter { it.category == "Brand Affine" }
        assertEquals(2, brandAffini.size)
        assertTrue(brandAffini.any { it.topic == "Specialized Bicycles" })
        assertTrue(brandAffini.any { it.topic == "Strava" })
        assertTrue(brandAffini.none { it.topic.contains("S.R.L.") })

        // 6. Post Salvato
        val saved = result.filter { it.category == "Post Salvato" }
        assertEquals(1, saved.size)
        assertEquals("bikepacking_official", saved.first().topic)

        // 7. Account Seguito
        val following = result.filter { it.category == "Account Seguito" }
        assertEquals(1, following.size)
        assertEquals("cycling_tips", following.first().topic)

        // 8. Luogo di Interesse
        val luoghi = result.filter { it.category == "Luogo di Interesse" }
        assertEquals(2, luoghi.size)
        assertTrue(luoghi.any { it.topic == "Bologna" })
        assertTrue(luoghi.any { it.topic == "Firenze" })

        // 9. Ensure technical noise was completely ignored
        assertTrue(result.none { it.topic.contains("Wi-Fi") || it.topic.contains("Facebook access") })
    }
}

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
        assertTrue(yourTopics.any { it.topic == "Specialty Coffee And Coffee Culture" })
        assertTrue(yourTopics.any { it.topic == "Interior Design" })

        // Verify ads_interests with mojibake fix
        val adsInterests = result.filter { it.category == "ads_interests" }
        assertEquals(2, adsInterests.size)
        assertTrue(adsInterests.any { it.topic == "Caffè E Pasticceria" })
        assertTrue(adsInterests.any { it.topic == "Technology" })

        // Verify recommended_topics deduplication
        val recommended = result.filter { it.category == "recommended_topics" }
        assertEquals(2, recommended.size) // "Technology" and "Rock music", duplicate "technology" removed
        assertTrue(recommended.any { it.topic.equals("Technology", ignoreCase = true) })
        assertTrue(recommended.any { it.topic == "Rock Music" })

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
            assertTrue(yourTopics.any { it.topic == "Mountain Bike (MTB)" })
            assertTrue(yourTopics.any { it.topic == "Ciclismo su Strada" })
            assertTrue(yourTopics.any { it.topic == "Intelligenza Artificiale" })
            assertTrue(yourTopics.any { it.topic == "Fotografia Paesaggistica" })
            assertTrue(yourTopics.any { it.topic == "Città Da Visitare" }) // Mojibake decoded properly
            assertTrue(yourTopics.any { it.topic == "Sviluppo Software" })
            assertTrue(yourTopics.any { it.topic == "Cucina Italiana" })
            assertTrue(yourTopics.any { it.topic == "Viaggi E Natura" })
            assertTrue(yourTopics.any { it.topic == "Cinema E Serie Tv" })
            assertTrue(yourTopics.any { it.topic == "Musica Indie Rock" })

            // Verify ads_interests
            val adsInterests = result.filter { it.category == "ads_interests" }
            assertEquals(5, adsInterests.size)
            assertTrue(adsInterests.any { it.topic == "E-commerce E Shopping" })
            assertTrue(adsInterests.any { it.topic == "Fitness E Benessere" })
            assertTrue(adsInterests.any { it.topic == "Gadget E Smartphone" })
            assertTrue(adsInterests.any { it.topic == "Scarpe Da Running" })
            assertTrue(adsInterests.any { it.topic == "Caffè Di Specialità" }) // Mojibake decoded properly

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

            // 2. profile_searches.json, profiles_you_have_favorited.json, posts_you_re_not_interested_in.json, hide_story_from.json, removed_suggestions.json (must be completely ignored)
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

            zos.putNextEntry(ZipEntry("preferences/profiles_you_have_favorited.json"))
            val favoritedJson = """
                [
                    { "title": "favorite_cyclist" }
                ]
            """.trimIndent()
            zos.write(favoritedJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("your_instagram_activity/content_preferences/posts_you_re_not_interested_in.json"))
            val notInterestedJson = """
                [
                    { "title": "unwanted_post" }
                ]
            """.trimIndent()
            zos.write(notInterestedJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("story_settings/hide_story_from.json"))
            val hideStoryJson = """
                [
                    { "title": "hidden_story_user" }
                ]
            """.trimIndent()
            zos.write(hideStoryJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("connections/removed_suggestions.json"))
            val removedSuggestionsJson = """
                [
                    { "title": "removed_suggestion_user" }
                ]
            """.trimIndent()
            zos.write(removedSuggestionsJson.toByteArray(Charsets.UTF_8))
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

            // 7. following.json, followers_1.json, recent_follow_requests.json (must be completely ignored)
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

            zos.putNextEntry(ZipEntry("connections/followers_and_following/followers_1.json"))
            val followersJson = """
                [
                    {
                        "title": "john_doe",
                        "string_list_data": [{ "value": "john_doe" }]
                    }
                ]
            """.trimIndent()
            zos.write(followersJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("connections/followers_and_following/recent_follow_requests.json"))
            val followRequestsJson = """
                {
                    "relationships_recent_follow_requests": [
                        { "title": "some_requester" }
                    ]
                }
            """.trimIndent()
            zos.write(followRequestsJson.toByteArray(Charsets.UTF_8))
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
        assertEquals("Gravel Bike", ricerche.first().topic)

        // 2. Profili Cercati, Preferiti, Post non di interesse, Storie nascoste e Suggerimenti rimossi devono essere ignorati
        assertTrue(result.none { it.category == "Profilo Cercato" })
        assertTrue(result.none { it.category.contains("favorit", ignoreCase = true) })
        assertTrue(result.none { it.category.contains("not_interest", ignoreCase = true) })
        assertTrue(result.none { it.category.contains("hide_stor", ignoreCase = true) })
        assertTrue(result.none { it.category.contains("suggest", ignoreCase = true) })
        assertTrue(result.none { it.topic.equals("Tadejpogacar", ignoreCase = true) })
        assertTrue(result.none { it.topic.equals("Favorite Cyclist", ignoreCase = true) })
        assertTrue(result.none { it.topic.equals("Unwanted Post", ignoreCase = true) })
        assertTrue(result.none { it.topic.equals("Hidden Story User", ignoreCase = true) })
        assertTrue(result.none { it.topic.equals("Removed Suggestion User", ignoreCase = true) })

        // 3. Link Visitato (verifying that "Centro assistenza Instagram" was filtered out)
        val linkVisitati = result.filter { it.category == "Link Visitato" }
        assertEquals(1, linkVisitati.size)
        assertEquals("Colnago V4rs Recensione", linkVisitati.first().topic)

        // 4. Inserzioni: Hashtag (verifying that "#" is cleaned, mapped to cluster, and "perte" is filtered out)
        val hashtags = result.filter { it.category == "Interesse (Hashtag)" }
        assertEquals(1, hashtags.size)
        assertEquals("Ciclismo su Strada", hashtags.first().topic)

        // 4b. Brand Visualizzato (suffix "Racing" removed)
        val brandVisualizzati = result.filter { it.category == "Brand Visualizzato" }
        assertEquals(1, brandVisualizzati.size)
        assertEquals("Rapha", brandVisualizzati.first().topic)

        // 5. Brand Affine (verifying that SRL agency noise was discarded and suffixes cleaned)
        val brandAffini = result.filter { it.category == "Brand Affine" }
        assertEquals(2, brandAffini.size)
        assertTrue(brandAffini.any { it.topic == "Specialized" })
        assertTrue(brandAffini.any { it.topic == "Strava" })
        assertTrue(brandAffini.none { it.topic.contains("S.R.L.") })

        // 6. Post Salvato
        val saved = result.filter { it.category == "Post Salvato" }
        assertEquals(1, saved.size)
        assertEquals("Bikepacking", saved.first().topic)

        // 7. Account Seguiti, Follower e Follow Requests devono essere ignorati
        val followItems = result.filter { it.category == "Account Seguito" || it.category.contains("follow", ignoreCase = true) }
        assertTrue(followItems.isEmpty())
        assertTrue(result.none { it.topic.equals("Cycling Tips", ignoreCase = true) })
        assertTrue(result.none { it.topic.equals("John Doe", ignoreCase = true) })
        assertTrue(result.none { it.topic.equals("Some Requester", ignoreCase = true) })

        // 8. Luogo di Interesse
        val luoghi = result.filter { it.category == "Luogo di Interesse" }
        assertEquals(2, luoghi.size)
        assertTrue(luoghi.any { it.topic == "Bologna" })
        assertTrue(luoghi.any { it.topic == "Firenze" })

        // 9. Ensure technical noise was completely ignored
        assertTrue(result.none { it.topic.contains("Wi-Fi") || it.topic.contains("Facebook access") })
    }

    @Test
    fun testNormalizeTopic_clusters() {
        // Mountain Bike (MTB)
        assertEquals("Mountain Bike (MTB)", parser.normalizeTopic("mtb", "Hashtag"))
        assertEquals("Mountain Bike (MTB)", parser.normalizeTopic("mtblife", "Hashtag"))
        assertEquals("Mountain Bike (MTB)", parser.normalizeTopic("mtblove", "Hashtag"))
        assertEquals("Mountain Bike (MTB)", parser.normalizeTopic("mountainbike", "Hashtag"))
        assertEquals("Mountain Bike (MTB)", parser.normalizeTopic("amflowbikes", "Hashtag"))

        // Ciclismo su Strada
        assertEquals("Ciclismo su Strada", parser.normalizeTopic("ciclismo", "Hashtag"))
        assertEquals("Ciclismo su Strada", parser.normalizeTopic("cycling", "Hashtag"))
        assertEquals("Ciclismo su Strada", parser.normalizeTopic("cyclinglife", "Hashtag"))
        assertEquals("Ciclismo su Strada", parser.normalizeTopic("cyclingkit", "Hashtag"))
        assertEquals("Ciclismo su Strada", parser.normalizeTopic("bici", "Hashtag"))
        assertEquals("Ciclismo su Strada", parser.normalizeTopic("ciclista", "Hashtag"))
        assertEquals("Ciclismo su Strada", parser.normalizeTopic("roadcycling", "Hashtag"))
        assertEquals("Ciclismo su Strada", parser.normalizeTopic("fromwhereiride", "Hashtag"))

        // Gravel Bike
        assertEquals("Gravel Bike", parser.normalizeTopic("gravel", "Hashtag"))
        assertEquals("Gravel Bike", parser.normalizeTopic("gravelbike", "Hashtag"))
        assertEquals("Gravel Bike", parser.normalizeTopic("gravelcycling", "Hashtag"))
        assertEquals("Gravel Bike", parser.normalizeTopic("avona32", "Hashtag"))

        // Strava
        assertEquals("Strava", parser.normalizeTopic("strava", "Hashtag"))
        assertEquals("Strava", parser.normalizeTopic("stravacycling", "Hashtag"))

        // Smart Trainer & Ciclismo Indoor (Magene/Elite)
        assertEquals("Smart Trainer & Ciclismo Indoor (Magene/Elite)", parser.normalizeTopic("magene", "Hashtag"))
        assertEquals("Smart Trainer & Ciclismo Indoor (Magene/Elite)", parser.normalizeTopic("magenet500", "Hashtag"))
        assertEquals("Smart Trainer & Ciclismo Indoor (Magene/Elite)", parser.normalizeTopic("wearemagenius", "Hashtag"))
        assertEquals("Smart Trainer & Ciclismo Indoor (Magene/Elite)", parser.normalizeTopic("biketrainer", "Hashtag"))

        // Triathlon & Ironman
        assertEquals("Triathlon & Ironman", parser.normalizeTopic("ironman", "Hashtag"))
        assertEquals("Triathlon & Ironman", parser.normalizeTopic("ironmanprep", "Hashtag"))
        assertEquals("Triathlon & Ironman", parser.normalizeTopic("ironmantri", "Hashtag"))
        assertEquals("Triathlon & Ironman", parser.normalizeTopic("triathlon", "Hashtag"))

        // Calcio
        assertEquals("Calcio", parser.normalizeTopic("calcio", "Hashtag"))
        assertEquals("Calcio", parser.normalizeTopic("football", "Hashtag"))
        // Scarta perte / generic
        assertEquals(null, parser.normalizeTopic("perte", "Hashtag"))
        assertEquals(null, parser.normalizeTopic("#adv", "Hashtag"))

        // Endurance & Nutrizione Sportiva
        assertEquals("Endurance & Nutrizione Sportiva", parser.normalizeTopic("endurance", "Hashtag"))
        assertEquals("Endurance & Nutrizione Sportiva", parser.normalizeTopic("4e", "Hashtag"))
        assertEquals("Endurance & Nutrizione Sportiva", parser.normalizeTopic("4endurance", "Hashtag"))
        assertEquals("Endurance & Nutrizione Sportiva", parser.normalizeTopic("beyourbestyou", "Hashtag"))

        // Pulizia suffissi generici (official, italia, ecc.)
        assertEquals("Decathlon", parser.normalizeTopic("Decathlon Italia", "Brand"))
        assertEquals("Rapha", parser.normalizeTopic("Rapha Racing", "Brand"))
    }

    @Test
    fun testFrequencyOrderingAndPrefixDeduplication() {
        val zipBytesOut = ByteArrayOutputStream()
        ZipOutputStream(zipBytesOut).use { zos ->
            zos.putNextEntry(ZipEntry("logged_information/recent_searches/word_or_phrase_searches.json"))
            val searchesJson = """
                {
                    "searches_keyword": [
                        { "string_map_data": { "Search": { "value": "mtb" } } },
                        { "string_map_data": { "Search": { "value": "mtblove" } } },
                        { "string_map_data": { "Search": { "value": "mtblife" } } },
                        { "string_map_data": { "Search": { "value": "Gravel bike" } } },
                        { "string_map_data": { "Search": { "value": "Decathlon" } } },
                        { "string_map_data": { "Search": { "value": "Decathlon Italia" } } }
                    ]
                }
            """.trimIndent()
            zos.write(searchesJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }

        val result = parser.parseInterestsFromStream(ByteArrayInputStream(zipBytesOut.toByteArray()))
        val searches = result.filter { it.category == "Ricerca" }

        // 1. Verifichiamo che i 3 elementi MTB siano confluiti tutti in un'unica entità
        val mtbItem = searches.firstOrNull { it.topic == "Mountain Bike (MTB)" }
        assertTrue(mtbItem != null)

        // 2. Verifichiamo che Decathlon e Decathlon Italia siano stati accorpati sotto "Decathlon"
        val decathlonItem = searches.firstOrNull { it.topic == "Decathlon" }
        assertTrue(decathlonItem != null)
        assertTrue(searches.none { it.topic == "Decathlon Italia" })

        // 3. Verifichiamo che l'elemento più frequente (MTB con 3 occorrenze) abbia extractedAt maggiore di Decathlon (2) e Gravel (1)
        val gravelItem = searches.firstOrNull { it.topic == "Gravel Bike" }
        assertTrue(gravelItem != null)

        assertTrue(mtbItem!!.extractedAt > decathlonItem!!.extractedAt)
        assertTrue(decathlonItem.extractedAt > gravelItem!!.extractedAt)

        // Poiché i risultati sono ordinati per extractedAt decrescente, MTB deve essere il primo
        assertEquals("Mountain Bike (MTB)", searches[0].topic)
        assertEquals("Decathlon", searches[1].topic)
        assertEquals("Gravel Bike", searches[2].topic)
    }
}

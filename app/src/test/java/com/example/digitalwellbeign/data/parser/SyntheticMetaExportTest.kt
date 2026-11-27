package com.example.digitalwellbeign.data.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Random
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Pure-JVM schema-faithful synthetic persona suite & 50 MiB compressed JSON-only performance benchmark
 * derived from the real Meta 2026 Instagram GDPR export structure (IT + EN + legacy schemas).
 */
class SyntheticMetaExportTest {

    private val parser = GdprZipParser()

    private fun buildMeta2026Post(
        ownerName: String,
        ownerUsername: String,
        hashtags: List<String>,
        timestampSec: Long,
        englishLabels: Boolean = false,
        feedback: String? = null,
        caption: String = "Sample post caption"
    ): String {
        val ownerTitle = if (englishLabels) "Author" else "Titolare"
        val nameLabel = if (englishLabels) "Name" else "Nome"
        val userLabel = if (englishLabels) "Username" else "Nome utente"
        val captionLabel = if (englishLabels) "Caption" else "Didascalia"
        val titleLabel = if (englishLabels) "Title" else "Titolo"
        val mediaTitle = if (englishLabels) "Media" else "Contenuti multimediali"

        val tagsJson = hashtags.joinToString(",") { tag ->
            """{ "label": "$nameLabel", "value": "$tag" }"""
        }
        val feedbackBlock = if (feedback != null) {
            """, { "label": "Feedback", "value": "$feedback" }"""
        } else {
            ""
        }

        return """
            {
              "timestamp": $timestampSec,
              "label_values": [
                { "label": "$captionLabel", "value": "$caption" },
                { "label": "$titleLabel", "value": "Ignored Title Field" }$feedbackBlock,
                {
                  "title": "$mediaTitle",
                  "dict": [
                    {
                      "title": "$ownerTitle",
                      "dict": [
                        {
                          "dict": [
                            { "label": "$nameLabel", "value": "$ownerName" },
                            { "label": "$userLabel", "value": "$ownerUsername" }
                          ]
                        }
                      ]
                    },
                    {
                      "title": "Hashtag",
                      "dict": [
                        { "dict": [ $tagsJson ] }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
    }

    private fun writeZipEntries(entries: List<Pair<String, String>>): File {
        val tempFile = File.createTempFile("synthetic_meta_", ".zip")
        ZipOutputStream(BufferedOutputStream(FileOutputStream(tempFile), 65_536)).use { zos ->
            for ((path, content) in entries) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return tempFile
    }

    @Test
    fun testPersona1_ItalianMeta2026_CyclingTechPhotography_NoThreadsOrCityLeakage() {
        val baseTs = 1710000000L
        val likedPosts = (0 until 18).map { i ->
            val monthOffset = (i % 6) * 30L * 86_400L
            when (i % 3) {
                0 -> buildMeta2026Post("Ciclismo Pro $i", "ciclismo_pro_$i", listOf("#ciclismo", "#mtb", "#bologna", "#perte"), baseTs + monthOffset)
                1 -> buildMeta2026Post("Tech Lab $i", "tech_lab_$i", listOf("#programmazione", "#kotlin", "#milano", "#fyp"), baseTs + monthOffset)
                else -> buildMeta2026Post("Foto Studio $i", "foto_studio_$i", listOf("#fotografia", "#reflex", "#roma", "#reels"), baseTs + monthOffset)
            }
        }

        val entries = listOf(
            "your_instagram_activity/likes/liked_posts.json" to "[${likedPosts.joinToString(",")}]",
            "your_instagram_activity/saved/saved_collections.json" to """
                [
                  {
                    "label_values": [
                      { "label": "Nome", "value": "Ciclismo, Fotografia" },
                      { "dict": [] }
                    ]
                  }
                ]
            """.trimIndent(),
            "connections/followers_and_following/following.json" to """
                { "relationships_following": [{ "title": "ciclismo_pro_0" }, { "title": "tech_lab_1" }] }
            """.trimIndent(),
            "your_instagram_activity/threads/following.json" to """
                { "relationships_following": [{ "title": "threads_only_leak_account" }] }
            """.trimIndent(),
            "ads_information/ads_and_topics/posts_you're_interested_or_not_interested_in.json" to """
                [
                  ${buildMeta2026Post("Spam Brand", "spam_brand", listOf("#cryptoscam"), baseTs, feedback = "Vedi meno")},
                  ${buildMeta2026Post("Dev Channel", "dev_channel", listOf("#programmazione"), baseTs + 86400 * 60, feedback = "Vedi altro")}
                ]
            """.trimIndent(),
            "personal_information/information_about_you/profile_based_in.json" to """
                [{ "label_values": [{ "label": "Citt\u00c3\u00a0", "value": "Bologna" }] }]
            """.trimIndent(),
            "personal_information/information_about_you/locations_of_interest.json" to """
                [{ "label_values": [{ "label": "Luoghi di interesse", "vec": [{ "value": "Milano" }, { "value": "Roma" }] }] }]
            """.trimIndent()
        )

        val zipForward = writeZipEntries(entries)
        val zipReversed = writeZipEntries(entries.reversed())
        try {
            val res1 = parser.parseInterestsFromFile(zipForward)
            val res2 = parser.parseInterestsFromFile(zipReversed)
            assertTrue(res1 is GdprImportResult.Success)
            assertTrue(res2 is GdprImportResult.Success)

            val macros1 = (res1 as GdprImportResult.Success).interests.filter { it.category == GdprZipParser.CATEGORY_MACRO_INTEREST }.map { it.topic }
            val macros2 = (res2 as GdprImportResult.Success).interests.filter { it.category == GdprZipParser.CATEGORY_MACRO_INTEREST }.map { it.topic }

            // Entry-order determinism
            assertEquals(macros1, macros2)

            // Ground-truth recall
            assertTrue(macros1.any { it.equals("Ciclismo", ignoreCase = true) })
            assertTrue(macros1.any { it.equals("Fotografia", ignoreCase = true) })
            assertTrue(macros1.any { it.equals("Programmazione", ignoreCase = true) })

            // Zero leakage of Threads, negative feedback, stopwords, or cities
            assertTrue(macros1.none { it.contains("Threads", ignoreCase = true) })
            assertTrue(macros1.none { it.contains("Cryptoscam", ignoreCase = true) })
            assertTrue(macros1.none { it.equals("Bologna", ignoreCase = true) || it.equals("Milano", ignoreCase = true) || it.equals("Roma", ignoreCase = true) })
        } finally {
            zipForward.delete()
            zipReversed.delete()
        }
    }

    @Test
    fun testPersona2_EnglishMeta2026_CookingTravelFitness() {
        val baseTs = 1710000000L
        val posts = (0 until 15).map { i ->
            val monthOffset = (i % 5) * 35L * 86_400L
            when (i % 3) {
                0 -> buildMeta2026Post("Chef Anna $i", "chef_anna_$i", listOf("#cooking", "#recipes"), baseTs + monthOffset, englishLabels = true)
                1 -> buildMeta2026Post("Wanderer $i", "wanderer_$i", listOf("#travel", "#hiking"), baseTs + monthOffset, englishLabels = true)
                else -> buildMeta2026Post("Fit Coach $i", "fit_coach_$i", listOf("#fitness", "#calisthenics"), baseTs + monthOffset, englishLabels = true)
            }
        }

        val zip = writeZipEntries(
            listOf(
                "your_instagram_activity/likes/liked_posts.json" to "[${posts.joinToString(",")}]",
                "your_instagram_activity/saved/saved_collections.json" to """
                    [{ "label_values": [{ "label": "Name", "value": "Cooking / Travel" }, { "dict": [] }] }]
                """.trimIndent(),
                "logged_information/recent_searches/word_or_phrase_searches.json" to """
                    [{ "label_values": [{ "label": "Search", "value": "calisthenics workout" }] }]
                """.trimIndent(),
                "personal_information/information_about_you/profile_based_in.json" to """
                    [{ "label_values": [{ "label": "City", "value": "London" }] }]
                """.trimIndent()
            )
        )

        try {
            val result = parser.parseInterestsFromFile(zip)
            assertTrue(result is GdprImportResult.Success)
            val macros = (result as GdprImportResult.Success).interests
                .filter { it.category == GdprZipParser.CATEGORY_MACRO_INTEREST }
                .map { it.topic }

            assertTrue(macros.any { it.equals("Cooking", ignoreCase = true) })
            assertTrue(macros.any { it.equals("Travel", ignoreCase = true) })
            assertTrue(macros.any { it.equals("Fitness", ignoreCase = true) || it.contains("Calisthenics", ignoreCase = true) })
            assertTrue(macros.none { it.contains("Ignored Title Field", ignoreCase = true) })
        } finally {
            zip.delete()
        }
    }

    @Test
    fun testPersona3_LegacySchema_GamingAndMusicWithMojibakeEmojis() {
        val baseTs = 1700000000L
        val legacyLiked = (0 until 10).joinToString(",") { i ->
            val tag = if (i % 2 == 0) "#retrogaming" else "#synthwave"
            """
                {
                  "title": "creator_legacy_$i",
                  "string_list_data": [
                    { "href": "https://instagram.com/p/$i", "value": "\u00f0\u009f\u0091\u008d", "timestamp": ${baseTs + i * 25L * 86_400L} },
                    { "value": "$tag" }
                  ]
                }
            """.trimIndent()
        }

        val zip = writeZipEntries(
            listOf(
                "likes/liked_posts.json" to """{ "likes_media_likes": [$legacyLiked] }""",
                "preferences/your_topics/your_topics.json" to """
                    { "topics_your_topics": [{ "string_map_data": { "Name": { "value": "Indie Gaming" } } }] }
                """.trimIndent()
            )
        )

        try {
            val result = parser.parseInterestsFromFile(zip)
            assertTrue(result is GdprImportResult.Success)
            val macros = (result as GdprImportResult.Success).interests
                .filter { it.category == GdprZipParser.CATEGORY_MACRO_INTEREST }
                .map { it.topic }

            assertTrue(macros.any { it.contains("Gaming", ignoreCase = true) })
            assertTrue(macros.any { it.contains("Synthwave", ignoreCase = true) })
        } finally {
            zip.delete()
        }
    }

    @Test
    fun testPersona4_SparseNewAccount_ReturnsValidFallbackInterests() {
        val zip = writeZipEntries(
            listOf(
                "logged_information/recent_searches/word_or_phrase_searches.json" to """
                    [{ "string_map_data": { "Search": { "value": "ceramica artigianale" } } }]
                """.trimIndent(),
                "preferences/your_topics/your_topics.json" to """
                    { "your_topics": ["Architettura", "Giardinaggio"] }
                """.trimIndent()
            )
        )
        try {
            val result = parser.parseInterestsFromFile(zip)
            assertTrue(result is GdprImportResult.Success)
            val macros = (result as GdprImportResult.Success).interests
                .filter { it.category == GdprZipParser.CATEGORY_MACRO_INTEREST }
                .map { it.topic }

            assertTrue(macros.size >= 2)
            assertTrue(macros.any { it.equals("Architettura", ignoreCase = true) })
            assertTrue(macros.any { it.equals("Giardinaggio", ignoreCase = true) })
        } finally {
            zip.delete()
        }
    }

    @Test
    fun testPersona5_AdHeavyNoisyProfile_ActiveLikesBeatPassiveAdsAndAdvertisers() {
        val baseTs = 1710000000L
        val passiveAds = (0 until 40).joinToString(",") { i ->
            buildMeta2026Post("MegaPromo Corp", "megapromo_corp", listOf("#megapromo$i", "#offerte", "#sconti"), baseTs + i * 86_400L)
        }
        val activeLikes = (0 until 12).joinToString(",") { i ->
            buildMeta2026Post("Arrampicata Club $i", "climb_club_$i", listOf("#arrampicata", "#bouldering"), baseTs + (i % 4) * 35L * 86_400L)
        }

        val zip = writeZipEntries(
            listOf(
                "ads_information/ads_and_topics/ads_viewed.json" to "[$passiveAds]",
                "ads_information/instagram_ads_and_businesses/advertisers_using_your_activity_or_information.json" to """
                    [{ "label_values": [{ "vec": [{ "value": "MegaPromo Corp S.R.L." }, { "value": "Spam Agency Ltd" }] }] }]
                """.trimIndent(),
                "your_instagram_activity/likes/liked_posts.json" to "[$activeLikes]"
            )
        )

        try {
            val result = parser.parseInterestsFromFile(zip)
            assertTrue(result is GdprImportResult.Success)
            val macros = (result as GdprImportResult.Success).interests
                .filter { it.category == GdprZipParser.CATEGORY_MACRO_INTEREST }
                .map { it.topic }

            assertTrue(macros.isNotEmpty())
            assertTrue(macros.take(3).any { it.equals("Arrampicata", ignoreCase = true) || it.equals("Bouldering", ignoreCase = true) })
            assertTrue(macros.none { it.contains("Megapromo", ignoreCase = true) })
        } finally {
            zip.delete()
        }
    }

    @Test
    fun testPerformanceBenchmark_50MiBCompressedJsonOnlyArchive() {
        val targetCompressedBytes = 50L * 1024L * 1024L
        val tempFile = File.createTempFile("benchmark_50mb_", ".zip")
        val rng = Random(42L)
        val alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789 "
        var totalUncompressedEstimate = 0L

        fun randomNoise(len: Int): String {
            val sb = StringBuilder(len)
            for (i in 0 until len) {
                sb.append(alphabet[rng.nextInt(alphabet.length)])
            }
            return sb.toString()
        }

        try {
            val baseTs = 1710000000L
            ZipOutputStream(BufferedOutputStream(FileOutputStream(tempFile), 65_536)).use { zos ->
                zos.setLevel(Deflater.BEST_SPEED)

                // 1. Small high-signal files
                zos.putNextEntry(ZipEntry("your_instagram_activity/saved/saved_collections.json"))
                val collections = """[{"label_values":[{"label":"Nome","value":"Ciclismo, Fotografia"},{"dict":[]}]}]""".toByteArray(Charsets.UTF_8)
                zos.write(collections)
                totalUncompressedEstimate += collections.size
                zos.closeEntry()

                // 2. Large liked_posts.json (~2,500 posts; parser stops at 1,500 and closes stream immediately)
                zos.putNextEntry(ZipEntry("your_instagram_activity/likes/liked_posts.json"))
                zos.write("[".toByteArray(Charsets.UTF_8))
                for (i in 0 until 2_500) {
                    if (i > 0) zos.write(",".toByteArray(Charsets.UTF_8))
                    val captionNoise = if (i >= GdprZipParser.MAX_LIKED_POSTS_TO_STREAM) randomNoise(4096) else "short caption $i"
                    val post = buildMeta2026Post(
                        ownerName = "Creator ${i % 25}",
                        ownerUsername = "creator_${i % 25}",
                        hashtags = listOf("#ciclismo", "#fotografia"),
                        timestampSec = baseTs + (i % 6) * 30L * 86_400L,
                        caption = captionNoise
                    ).toByteArray(Charsets.UTF_8)
                    zos.write(post)
                    totalUncompressedEstimate += post.size
                }
                zos.write("]".toByteArray(Charsets.UTF_8))
                zos.closeEntry()

                // 3. Large irrelevant JSON entries (stories_viewed.json & messages) pushed until archive >= 50 MiB compressed
                var chunkIndex = 0
                zos.putNextEntry(ZipEntry("your_instagram_activity/story_interactions/stories_viewed.json"))
                zos.write("[".toByteArray(Charsets.UTF_8))
                val chunkBytes = ByteArray(16_384)
                while (tempFile.length() < targetCompressedBytes) {
                    if (chunkIndex > 0) zos.write(",".toByteArray(Charsets.UTF_8))
                    // High-entropy JSON string so Deflate reaches 50 MiB compressed quickly without huge uncompressed bloat
                    for (j in chunkBytes.indices) {
                        chunkBytes[j] = alphabet[rng.nextInt(alphabet.length)].code.toByte()
                    }
                    val prefix = """{"v":"""".toByteArray(Charsets.UTF_8)
                    val suffix = """"}""".toByteArray(Charsets.UTF_8)
                    zos.write(prefix)
                    zos.write(chunkBytes)
                    zos.write(suffix)
                    totalUncompressedEstimate += prefix.size + chunkBytes.size + suffix.size
                    chunkIndex++
                }
                zos.write("]".toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            assertTrue("Expected >= 50 MiB compressed zip, got ${tempFile.length()}", tempFile.length() >= targetCompressedBytes)

            val result = parser.parseInterestsFromFile(tempFile)
            assertTrue("Expected Success, got $result", result is GdprImportResult.Success)
            val success = result as GdprImportResult.Success
            val telemetry = success.telemetry

            println(
                "50MiB Benchmark Telemetry -> size=${telemetry.compressedSizeBytes}B " +
                    "lookup=${telemetry.entryLookupMs}ms parse=${telemetry.parseMs}ms " +
                    "compact=${telemetry.compactorMs}ms total=${telemetry.totalMs}ms " +
                    "decompressed=${telemetry.decompressedBytesRead}B / estUncompressed=${totalUncompressedEstimate}B"
            )

            // Deterministic work bound: ZipFile skips irrelevant entries & stops at maxPosts
            assertTrue(
                "Expected decompressedBytesRead (${telemetry.decompressedBytesRead}) << uncompressed archive ($totalUncompressedEstimate)",
                telemetry.decompressedBytesRead < totalUncompressedEstimate / 4
            )
            // CI-safe JVM latency ceiling (< 10s, expected < 1s)
            assertTrue("Expected totalMs < 10_000, got ${telemetry.totalMs}ms", telemetry.totalMs < 10_000L)
            assertTrue(success.interests.any { it.topic.equals("Ciclismo", ignoreCase = true) })
        } finally {
            tempFile.delete()
        }
    }
}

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
 * filtra i file JSON contenenti interessi e topic inferiti, gestisce la variazione di schema
 * dei dump di Meta e corregge le sequenze testuali affette dal noto Mojibake.
 */
class GdprZipParser(private val contentResolver: ContentResolver) {

    companion object {
        /**
         * Parole chiave per identificare i file JSON contenenti interessi, argomenti e raccomandazioni.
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
                        val category = extractCategory(entry.name)
                        try {
                            val jsonContent = readEntryContent(zipStream)
                            val jsonElement = JsonParser.parseString(jsonContent)
                            val topics = mutableListOf<String>()
                            extractTopics(jsonElement, category, topics)

                            for (topic in topics) {
                                extractedInterests.add(
                                    UserInterestEntity(
                                        category = category,
                                        topic = topic,
                                        extractedAt = now
                                    )
                                )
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

        // Deduplica per categoria e topic (case-insensitive) preservando l'ordine
        return extractedInterests.distinctBy {
            "${it.category.lowercase(Locale.ROOT)}:${it.topic.trim().lowercase(Locale.ROOT)}"
        }
    }

    /**
     * Verifica se una [ZipEntry] corrisponde a un file .json rilevante per l'estrazione di topic e interessi.
     */
    private fun isRelevantEntry(entry: ZipEntry): Boolean {
        if (entry.isDirectory) return false
        val normalizedName = entry.name.lowercase(Locale.ROOT)
        if (!normalizedName.endsWith(".json")) return false
        return RELEVANT_KEYWORDS.any { normalizedName.contains(it) }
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
     * Funzione ricorsiva che analizza un [JsonElement] per estrarre in modo intelligente i valori testuali
     * degli interessi, tenendo conto delle diverse strutture JSON usate da Meta (es. string_map_data,
     * label_values, liste di stringhe, o oggetti con chiavi value, title, name).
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
     * Valida se una stringa estratta può rappresentare un interesse o topic utente valido.
     */
    private fun isValidTopic(text: String, category: String): Boolean {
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

        // Ignora etichette generiche dei metadati
        val lower = trimmed.lowercase(Locale.ROOT)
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

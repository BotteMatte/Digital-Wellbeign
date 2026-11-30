package com.example.digitalwellbeign.data.remote

import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonSyntaxException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.nio.charset.StandardCharsets
import kotlin.coroutines.resume

sealed class PhraseGenerationResult {
    data class Success(
        val phrases: List<ValidatedPhrase>,
        val latencyMs: Long,
        val httpStatus: Int,
        val rejectedCount: Int
    ) : PhraseGenerationResult()

    data class NonRetryableError(
        val httpStatus: Int,
        val reason: String
    ) : PhraseGenerationResult()

    data class RetryableError(
        val httpStatus: Int?,
        val reason: String
    ) : PhraseGenerationResult()
}

/**
 * Zero-dependency HTTPS client calling the Google Gemini REST `generateContent` endpoint
 * via JDK `HttpURLConnection` + bundled `Gson`.
 *
 * Security invariants:
 * - API key is transmitted exclusively via `x-goog-api-key` header (never query params).
 * - API key is redacted from all logged telemetry strings.
 * - Only coarse macro-interests and a boolean `allowPlaceSlot` leave the device.
 */
class GeminiPhraseClient(
    private val validator: PhraseBatchValidator = PhraseBatchValidator(),
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val connectionFactory: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
    private val logger: (String) -> Unit = { msg -> runCatching { Log.i(LOG_TAG, msg) } },
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS
) {

    companion object {
        const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com"
        const val DEFAULT_CONNECT_TIMEOUT_MS = 10_000
        const val DEFAULT_READ_TIMEOUT_MS = 20_000
        const val MAX_OUTPUT_TOKENS = 4096
        const val LOG_TAG = "Gemini"
        private val VALID_MODEL_REGEX = Regex("^[a-zA-Z0-9._-]+$")
        private val NON_RETRYABLE_HTTP_CODES = setOf(400, 401, 403, 404, 429)
        private val FALLBACK_ELIGIBLE_NON_RETRYABLE_HTTP_CODES = setOf(404, 429)
    }

    private val gson = Gson()

    suspend fun generateBatch(
        macroInterests: List<String>,
        allowPlaceSlot: Boolean,
        model: String,
        apiKey: String,
        fallbackModel: String? = null
    ): PhraseGenerationResult = withContext(Dispatchers.IO) {
        val cleanModel = model.trim()
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            logTelemetry(cleanModel, 0L, 401, 0, 0, "Missing API key", cleanKey)
            return@withContext PhraseGenerationResult.NonRetryableError(401, "Missing API key")
        }
        if (!VALID_MODEL_REGEX.matches(cleanModel)) {
            logTelemetry(cleanModel, 0L, 400, 0, 0, "Invalid model identifier", cleanKey)
            return@withContext PhraseGenerationResult.NonRetryableError(400, "Invalid model identifier")
        }

        val cappedInterests = macroInterests
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(15)
        if (cappedInterests.isEmpty()) {
            logTelemetry(cleanModel, 0L, 400, 0, 0, "No macro interests", cleanKey)
            return@withContext PhraseGenerationResult.NonRetryableError(400, "No macro interests")
        }

        val primaryResult = executeSingleModel(cappedInterests, allowPlaceSlot, cleanModel, cleanKey)
        if (primaryResult is PhraseGenerationResult.Success) {
            return@withContext primaryResult
        }

        val cleanFallback = fallbackModel?.trim()?.takeIf {
            it.isNotEmpty() && VALID_MODEL_REGEX.matches(it) && !it.equals(cleanModel, ignoreCase = true)
        }
        val shouldFallback = when (primaryResult) {
            is PhraseGenerationResult.RetryableError -> true
            is PhraseGenerationResult.NonRetryableError ->
                primaryResult.httpStatus in FALLBACK_ELIGIBLE_NON_RETRYABLE_HTTP_CODES
            is PhraseGenerationResult.Success -> false
        }
        if (cleanFallback == null || !shouldFallback) {
            return@withContext primaryResult
        }

        val primaryReason = when (primaryResult) {
            is PhraseGenerationResult.RetryableError -> primaryResult.reason
            is PhraseGenerationResult.NonRetryableError -> primaryResult.reason
            is PhraseGenerationResult.Success -> ""
        }
        logger("Primary model=$cleanModel failed ($primaryReason); retrying with fallback model=$cleanFallback")

        val fallbackResult = executeSingleModel(cappedInterests, allowPlaceSlot, cleanFallback, cleanKey)
        if (fallbackResult is PhraseGenerationResult.Success) {
            return@withContext fallbackResult
        }

        // Preserve retryability if the primary model hit a transient error (e.g. HTTP 503).
        if (primaryResult is PhraseGenerationResult.RetryableError &&
            fallbackResult is PhraseGenerationResult.NonRetryableError
        ) {
            return@withContext PhraseGenerationResult.RetryableError(
                httpStatus = primaryResult.httpStatus,
                reason = "$primaryReason; fallback $cleanFallback failed: ${fallbackResult.reason}"
            )
        }
        fallbackResult
    }

    private suspend fun executeSingleModel(
        cappedInterests: List<String>,
        allowPlaceSlot: Boolean,
        cleanModel: String,
        cleanKey: String
    ): PhraseGenerationResult {
        logger("Calling Gemini model=$cleanModel interests=${cappedInterests.size} allowPlaceSlot=$allowPlaceSlot")

        val startMs = System.currentTimeMillis()
        val endpointUrl = URL("${baseUrl.trimEnd('/')}/v1beta/models/$cleanModel:generateContent")
        val requestBody = buildRequestBodyJson(cappedInterests, allowPlaceSlot, cleanModel)

        val connection = try {
            connectionFactory(endpointUrl)
        } catch (e: IOException) {
            val reason = redact(e.message ?: "Connection creation failed", cleanKey)
            logTelemetry(cleanModel, System.currentTimeMillis() - startMs, null, 0, 0, reason, cleanKey)
            return PhraseGenerationResult.RetryableError(null, reason)
        }

        val responsePair = try {
            executePostCancellable(connection, cleanKey, requestBody)
        } catch (e: SocketTimeoutException) {
            val reason = redact("Timeout: ${e.message ?: "read/connect timed out"}", cleanKey)
            logTelemetry(cleanModel, System.currentTimeMillis() - startMs, null, 0, 0, reason, cleanKey)
            return PhraseGenerationResult.RetryableError(null, reason)
        } catch (e: IOException) {
            val reason = redact("IO error: ${e.message ?: "network failure"}", cleanKey)
            logTelemetry(cleanModel, System.currentTimeMillis() - startMs, null, 0, 0, reason, cleanKey)
            return PhraseGenerationResult.RetryableError(null, reason)
        }

        val (httpCode, responseBody) = responsePair
        val latencyMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)

        if (httpCode != HttpURLConnection.HTTP_OK) {
            val errorSnippet = responseBody.replace(Regex("[\\r\\n]+"), " ").trim().take(300)
            val reason = redact(
                if (errorSnippet.isNotEmpty()) "HTTP $httpCode ($errorSnippet)" else "HTTP $httpCode",
                cleanKey
            )
            logTelemetry(cleanModel, latencyMs, httpCode, 0, 0, reason, cleanKey)
            return if (httpCode in NON_RETRYABLE_HTTP_CODES) {
                PhraseGenerationResult.NonRetryableError(httpCode, reason)
            } else {
                PhraseGenerationResult.RetryableError(httpCode, reason)
            }
        }

        val usageMetadata = extractUsageMetadataJson(responseBody)
        val parsed = parseAndValidateResponse(responseBody, allowPlaceSlot)
        if (parsed == null) {
            val reason = "Malformed or truncated Gemini JSON response"
            logTelemetry(cleanModel, latencyMs, httpCode, 0, 0, reason, cleanKey, usageMetadata)
            return PhraseGenerationResult.RetryableError(httpCode, reason)
        }

        if (parsed.accepted.isEmpty()) {
            val reason = "Too few valid phrases after validation (rejected=${parsed.rejectedCount})"
            logTelemetry(cleanModel, latencyMs, httpCode, 0, parsed.rejectedCount, reason, cleanKey, usageMetadata)
            return PhraseGenerationResult.RetryableError(httpCode, reason)
        }

        logTelemetry(cleanModel, latencyMs, httpCode, parsed.accepted.size, parsed.rejectedCount, "OK", cleanKey, usageMetadata)
        parsed.accepted.forEachIndexed { index, phrase ->
            logger(
                redact(
                    "phrase[${index + 1}/${parsed.accepted.size}] [${phrase.timeSlot}] (${phrase.sourceTopic}): ${phrase.text}",
                    cleanKey
                )
            )
        }
        return PhraseGenerationResult.Success(
            phrases = parsed.accepted,
            latencyMs = latencyMs,
            httpStatus = httpCode,
            rejectedCount = parsed.rejectedCount
        )
    }

    private suspend fun executePostCancellable(
        connection: HttpURLConnection,
        apiKey: String,
        body: String
    ): Pair<Int, String> = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation {
            runCatching { connection.disconnect() }
        }
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("x-goog-api-key", apiKey)

            connection.outputStream.use { out ->
                out.write(body.toByteArray(StandardCharsets.UTF_8))
                out.flush()
            }

            val statusCode = connection.responseCode
            val stream = if (statusCode in 200..299) connection.inputStream else connection.errorStream
            val responseText = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() } ?: ""
            if (cont.isActive) {
                cont.resume(statusCode to responseText)
            }
        } catch (e: IOException) {
            if (cont.isActive) {
                throw e
            }
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    internal fun buildRequestBodyJson(
        macroInterests: List<String>,
        allowPlaceSlot: Boolean,
        model: String = ""
    ): String {
        val interestsLine = macroInterests.joinToString(", ")
        val placeInstruction = if (allowPlaceSlot) {
            "Puoi usare il segnaposto letterale {place} in al massimo 6 frasi quando ha senso naturale (es. \"vicino a {place}\"). Non inventare mai nomi reali di città."
        } else {
            "Non usare alcun segnaposto tra parentesi graffe (non usare {place}) e non menzionare nomi di città."
        }

        val prompt = buildString {
            append("Genera esattamente 24 brevi frasi in italiano di positive mind-wandering ")
            append("(spunti costruttivi, gentili e non giudicanti che invitano a staccare dallo scrolling passivo ")
            append("e pensare o dedicarsi ad attività offline reali).\n")
            append("Macro-interessi dell'utente: ").append(interestsLine).append(".\n")
            append("Distribuzione obbligatoria: 8 frasi con time_slot=\"DAY\" (attività pratiche/all'aperto 08:00-20:00), ")
            append("8 frasi con time_slot=\"NIGHT\" (riflessioni serene o pianificazione per domani 20:00-08:00), ")
            append("8 frasi con time_slot=\"ANY\" (valide a qualsiasi ora).\n")
            append("Vincoli: ogni frase deve essere tra 20 e 140 caratteri, senza markdown, senza virgolette esterne, senza URL. ")
            append(placeInstruction)
        }

        val root = JsonObject().apply {
            add("contents", JsonArray().apply {
                add(JsonObject().apply {
                    add("parts", JsonArray().apply {
                        add(JsonObject().apply {
                            addProperty("text", prompt)
                        })
                    })
                })
            })
            add("generationConfig", JsonObject().apply {
                addProperty("responseMimeType", "application/json")
                addProperty("maxOutputTokens", MAX_OUTPUT_TOKENS)
                add("thinkingConfig", JsonObject().apply {
                    if (model.startsWith("gemini-2.5", ignoreCase = true)) {
                        addProperty("thinkingBudget", 0)
                    } else {
                        addProperty("thinkingLevel", "minimal")
                    }
                })
                add("responseSchema", buildResponseSchema())
            })
        }
        return gson.toJson(root)
    }

    private fun buildResponseSchema(): JsonObject {
        val phraseItemProps = JsonObject().apply {
            add("text", JsonObject().apply { addProperty("type", "STRING") })
            add("time_slot", JsonObject().apply {
                addProperty("type", "STRING")
                add("enum", JsonArray().apply {
                    add("DAY")
                    add("NIGHT")
                    add("ANY")
                })
            })
            add("topic", JsonObject().apply { addProperty("type", "STRING") })
        }

        val phraseItemSchema = JsonObject().apply {
            addProperty("type", "OBJECT")
            add("properties", phraseItemProps)
            add("required", JsonArray().apply {
                add("text")
                add("time_slot")
                add("topic")
            })
        }

        return JsonObject().apply {
            addProperty("type", "OBJECT")
            add("properties", JsonObject().apply {
                add("phrases", JsonObject().apply {
                    addProperty("type", "ARRAY")
                    add("items", phraseItemSchema)
                })
            })
            add("required", JsonArray().apply { add("phrases") })
        }
    }

    private fun parseAndValidateResponse(
        responseBody: String,
        allowPlaceSlot: Boolean
    ): ValidationResult? {
        return try {
            val root = JsonParser.parseString(responseBody).asJsonObject
            val candidates = root.getAsJsonArray("candidates") ?: return null
            if (candidates.size() == 0) return null

            val firstCandidate = candidates[0].asJsonObject
            val finishReason = firstCandidate.get("finishReason")?.takeIf { !it.isJsonNull }?.asString
            if (finishReason == "MAX_TOKENS") return null

            val parts = firstCandidate
                .getAsJsonObject("content")
                ?.getAsJsonArray("parts")
                ?: return null
            if (parts.size() == 0) return null

            val payloadText = parts[0].asJsonObject.get("text")?.asString ?: return null
            val payloadObj = JsonParser.parseString(payloadText).asJsonObject
            val phrasesArray = payloadObj.getAsJsonArray("phrases") ?: return null

            val rawList = mutableListOf<RawPhraseCandidate>()
            for (elem in phrasesArray) {
                if (!elem.isJsonObject) continue
                val obj = elem.asJsonObject
                rawList.add(
                    RawPhraseCandidate(
                        text = obj.get("text")?.takeIf { !it.isJsonNull }?.asString,
                        timeSlot = obj.get("time_slot")?.takeIf { !it.isJsonNull }?.asString,
                        topic = obj.get("topic")?.takeIf { !it.isJsonNull }?.asString
                    )
                )
            }
            validator.validate(rawList, allowPlaceSlot = allowPlaceSlot)
        } catch (_: JsonSyntaxException) {
            null
        } catch (_: IllegalStateException) {
            null
        }
    }

    private fun extractUsageMetadataJson(responseBody: String): String? {
        return try {
            val root = JsonParser.parseString(responseBody).asJsonObject
            root.get("usageMetadata")?.takeIf { it.isJsonObject }?.toString()
        } catch (_: JsonSyntaxException) {
            null
        } catch (_: IllegalStateException) {
            null
        }
    }

    private fun logTelemetry(
        model: String,
        latencyMs: Long,
        httpStatus: Int?,
        accepted: Int,
        rejected: Int,
        status: String,
        apiKey: String,
        usageMetadata: String? = null
    ) {
        val raw = "model=$model latencyMs=$latencyMs httpStatus=$httpStatus accepted=$accepted rejected=$rejected status=$status usageMetadata=${usageMetadata ?: "none"}"
        logger(redact(raw, apiKey))
    }

    private fun redact(input: String, secret: String): String {
        return if (secret.isNotEmpty()) input.replace(secret, "[REDACTED]") else input
    }
}

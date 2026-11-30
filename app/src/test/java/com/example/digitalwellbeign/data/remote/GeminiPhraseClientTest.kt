package com.example.digitalwellbeign.data.remote

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets

class GeminiPhraseClientTest {

    private fun startServer(
        statusCode: Int,
        body: String,
        onHeaderCaptured: (String?) -> Unit = {}
    ): Pair<HttpServer, String> {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            onHeaderCaptured(exchange.requestHeaders.getFirst("x-goog-api-key"))
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(statusCode, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        return server to "http://127.0.0.1:${server.address.port}"
    }

    @Test
    fun parsesValidStructuredJsonResponseAndSendsHeaderKeyWithoutLoggingIt() = runTest {
        val secretKey = "AIzaSySecretTestKey987654321"
        val innerJson = """
            {"phrases":[
              {"text":"Esci a fare un breve giro in bici oggi pomeriggio?","time_slot":"DAY","topic":"Ciclismo"},
              {"text":"Pianifica la prossima uscita in bici per il weekend.","time_slot":"NIGHT","topic":"Ciclismo"},
              {"text":"Quale salita ti piacerebbe fare vicino a {place}?","time_slot":"ANY","topic":"Ciclismo"}
            ]}
        """.trimIndent().replace("\"", "\\\"").replace("\n", "")
        val envelope = """{"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"$innerJson"}]}}],"usageMetadata":{"promptTokenCount":120,"candidatesTokenCount":340,"totalTokenCount":460}}"""

        var capturedHeader: String? = null
        val logs = mutableListOf<String>()
        val (server, baseUrl) = startServer(200, envelope) { capturedHeader = it }
        try {
            val client = GeminiPhraseClient(
                baseUrl = baseUrl,
                logger = { logs.add(it) }
            )
            val result = client.generateBatch(
                macroInterests = listOf("Ciclismo"),
                allowPlaceSlot = true,
                model = "gemini-2.5-flash",
                apiKey = secretKey
            )

            assertTrue(result is PhraseGenerationResult.Success)
            val success = result as PhraseGenerationResult.Success
            assertEquals(3, success.phrases.size)
            assertEquals(200, success.httpStatus)
            assertEquals(secretKey, capturedHeader)
            assertTrue(logs.isNotEmpty())
            assertTrue(logs.none { it.contains(secretKey) })
            assertTrue(logs.any { it.contains("usageMetadata={\"promptTokenCount\":120,\"candidatesTokenCount\":340,\"totalTokenCount\":460}") })
            assertTrue(logs.any { it.contains("phrase[1/3] [DAY] (Ciclismo): Esci a fare un breve giro in bici oggi pomeriggio?") })
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun classifies400_401_403_404_429AsNonRetryableAndRedactsKey() = runTest {
        val secretKey = "AIzaSySecretKey429Test"
        for (code in listOf(400, 401, 403, 404, 429)) {
            val logs = mutableListOf<String>()
            val (server, baseUrl) = startServer(code, """{"error":"denied"}""")
            try {
                val client = GeminiPhraseClient(baseUrl = baseUrl, logger = { logs.add(it) })
                val result = client.generateBatch(listOf("Ciclismo"), false, "gemini-2.5-flash", secretKey)
                assertTrue("Expected NonRetryableError for $code", result is PhraseGenerationResult.NonRetryableError)
                assertEquals(code, (result as PhraseGenerationResult.NonRetryableError).httpStatus)
                assertFalse(result.reason.contains(secretKey))
                assertTrue(logs.none { it.contains(secretKey) })
            } finally {
                server.stop(0)
            }
        }
    }

    @Test
    fun classifies500AndMaxTokensAndIoExceptionsAsRetryable() = runTest {
        val secretKey = "AIzaSyRetrySecretKey"
        val logs = mutableListOf<String>()

        // HTTP 500
        val (server500, url500) = startServer(500, """{"error":"internal"}""")
        try {
            val client = GeminiPhraseClient(baseUrl = url500, logger = { logs.add(it) })
            val res = client.generateBatch(listOf("Ciclismo"), false, "gemini-2.5-flash", secretKey)
            assertTrue(res is PhraseGenerationResult.RetryableError)
            assertEquals(500, (res as PhraseGenerationResult.RetryableError).httpStatus)
        } finally {
            server500.stop(0)
        }

        // MAX_TOKENS
        val maxTokensBody = """{"candidates":[{"finishReason":"MAX_TOKENS","content":{"parts":[{"text":"{\"phrases\":["}]}}]}"""
        val (serverTrunc, urlTrunc) = startServer(200, maxTokensBody)
        try {
            val client = GeminiPhraseClient(baseUrl = urlTrunc, logger = { logs.add(it) })
            val res = client.generateBatch(listOf("Ciclismo"), false, "gemini-2.5-flash", secretKey)
            assertTrue(res is PhraseGenerationResult.RetryableError)
        } finally {
            serverTrunc.stop(0)
        }

        // SocketTimeoutException & IOException with secret in message
        val timeoutClient = GeminiPhraseClient(
            connectionFactory = { throw SocketTimeoutException("timeout with $secretKey") },
            logger = { logs.add(it) }
        )
        val timeoutRes = timeoutClient.generateBatch(listOf("Ciclismo"), false, "gemini-2.5-flash", secretKey)
        assertTrue(timeoutRes is PhraseGenerationResult.RetryableError)
        assertFalse((timeoutRes as PhraseGenerationResult.RetryableError).reason.contains(secretKey))

        val ioClient = GeminiPhraseClient(
            connectionFactory = { throw IOException("io failure $secretKey") },
            logger = { logs.add(it) }
        )
        val ioRes = ioClient.generateBatch(listOf("Ciclismo"), false, "gemini-2.5-flash", secretKey)
        assertTrue(ioRes is PhraseGenerationResult.RetryableError)
        assertFalse((ioRes as PhraseGenerationResult.RetryableError).reason.contains(secretKey))
        assertTrue(logs.none { it.contains(secretKey) })
    }

    @Test
    fun buildsThinkingLevelForGemini3AndThinkingBudgetForGemini25() {
        val client = GeminiPhraseClient()
        val body35 = client.buildRequestBodyJson(listOf("Ciclismo"), false, "gemini-3.5-flash-lite")
        assertTrue(body35.contains("\"thinkingLevel\":\"minimal\""))
        assertFalse(body35.contains("thinkingBudget"))

        val body25 = client.buildRequestBodyJson(listOf("Ciclismo"), false, "gemini-2.5-flash")
        assertTrue(body25.contains("\"thinkingBudget\":0"))
        assertFalse(body25.contains("thinkingLevel"))

        val body31 = client.buildRequestBodyJson(listOf("Ciclismo"), false, "gemini-3.1-flash-lite")
        assertTrue(body31.contains("\"thinkingLevel\":\"minimal\""))
        assertFalse(body31.contains("thinkingBudget"))
    }

    @Test
    fun fallsBackToGemini31FlashLiteWhenPrimaryReturns503() = runTest {
        val secretKey = "AIzaSyFallbackTestKey12345"
        val innerJson = """
            {"phrases":[
              {"text":"Fai una breve passeggiata all'aria aperta senza telefono.","time_slot":"DAY","topic":"Ciclismo"},
              {"text":"Pianifica la prossima uscita in bici per il fine settimana.","time_slot":"NIGHT","topic":"Ciclismo"},
              {"text":"Prenditi cinque minuti per preparare il percorso di domani.","time_slot":"ANY","topic":"Ciclismo"}
            ]}
        """.trimIndent().replace("\"", "\\\"").replace("\n", "")
        val successEnvelope = """{"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"$innerJson"}]}}]}"""

        val requestedPaths = mutableListOf<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val path = exchange.requestURI.path
            requestedPaths.add(path)
            val (code, body) = if (path.contains("gemini-3.5-flash-lite")) {
                503 to """{"error":{"code":503,"status":"UNAVAILABLE"}}"""
            } else {
                200 to successEnvelope
            }
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(code, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val logs = mutableListOf<String>()
            val client = GeminiPhraseClient(baseUrl = baseUrl, logger = { logs.add(it) })

            val result = client.generateBatch(
                macroInterests = listOf("Ciclismo"),
                allowPlaceSlot = false,
                model = "gemini-3.5-flash-lite",
                apiKey = secretKey,
                fallbackModel = "gemini-3.1-flash-lite"
            )

            assertTrue(result is PhraseGenerationResult.Success)
            assertEquals(2, requestedPaths.size)
            assertTrue(requestedPaths[0].contains("/models/gemini-3.5-flash-lite:generateContent"))
            assertTrue(requestedPaths[1].contains("/models/gemini-3.1-flash-lite:generateContent"))
            assertTrue(logs.none { it.contains(secretKey) })
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun doesNotFallbackOnAuthFailure401() = runTest {
        val requestedPaths = mutableListOf<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            requestedPaths.add(exchange.requestURI.path)
            val bytes = """{"error":"unauthorized"}""".toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(401, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val client = GeminiPhraseClient(baseUrl = "http://127.0.0.1:${server.address.port}", logger = {})
            val result = client.generateBatch(
                macroInterests = listOf("Ciclismo"),
                allowPlaceSlot = false,
                model = "gemini-3.5-flash-lite",
                apiKey = "bad-key",
                fallbackModel = "gemini-3.1-flash-lite"
            )
            assertTrue(result is PhraseGenerationResult.NonRetryableError)
            assertEquals(1, requestedPaths.size)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun preservesRetryableErrorWhenPrimaryReturns503AndFallbackReturns429() = runTest {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val path = exchange.requestURI.path
            val (code, body) = if (path.contains("gemini-3.5-flash-lite")) {
                503 to """{"error":"overloaded"}"""
            } else {
                429 to """{"error":"rate_limited"}"""
            }
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(code, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val client = GeminiPhraseClient(baseUrl = "http://127.0.0.1:${server.address.port}", logger = {})
            val result = client.generateBatch(
                macroInterests = listOf("Ciclismo"),
                allowPlaceSlot = false,
                model = "gemini-3.5-flash-lite",
                apiKey = "valid-key",
                fallbackModel = "gemini-3.1-flash-lite"
            )
            assertTrue(result is PhraseGenerationResult.RetryableError)
            assertEquals(503, (result as PhraseGenerationResult.RetryableError).httpStatus)
        } finally {
            server.stop(0)
        }
    }
}

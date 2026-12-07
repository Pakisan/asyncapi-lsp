package com.asyncapi.lsp.reference

import com.asyncapi.lsp.reference.cache.NoopDocumentCache
import com.asyncapi.lsp.reference.format.DocumentFormat
import com.asyncapi.lsp.reference.format.FormatRegistry
import com.asyncapi.lsp.reference.policy.RemoteAccessPolicy
import com.asyncapi.lsp.reference.policy.RemoteHostAccess
import com.asyncapi.lsp.reference.policy.ResolutionLimits
import com.asyncapi.lsp.reference.source.HttpContentSource
import com.asyncapi.lsp.reference.source.SourceLoadResult
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient

/**
 * Fetching a referenced document, against a real server on the loopback interface.
 *
 * A stub server rather than a mocked client, because most of what this source has to get right is
 * in the protocol itself - status codes, redirects, content types, response size - and a mock would
 * only assert that the code does what it was written to do.
 *
 * @author Pavel Bodiachevskii
 */
class HttpContentSourceTest {

    private lateinit var server: HttpServer
    private lateinit var baseUrl: String

    private val httpClient: HttpClient = HttpClient.newBuilder()
        // The source follows redirects itself, one hop at a time, so that each hop is checked
        // against the access policy.
        .followRedirects(HttpClient.Redirect.NEVER)
        .build()

    @Before
    fun startServer() {
        server = HttpServer.create(InetSocketAddress(LOOPBACK, 0), 0)

        server.createContext("/avro.json") { exchange ->
            val body = """{"type":"record","name":"User"}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/vnd.apache.avro+json;version=1.9.0")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.createContext("/missing") { exchange ->
            exchange.sendResponseHeaders(404, -1)
            exchange.close()
        }
        server.createContext("/huge") { exchange ->
            val body = ByteArray(64 * 1024) { 'a'.code.toByte() }
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.createContext("/redirect") { exchange ->
            exchange.responseHeaders.add("Location", "/avro.json")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }

        server.start()
        baseUrl = "http://$LOOPBACK:${server.address.port}"
    }

    @After
    fun stopServer() {
        server.stop(0)
    }

    // ── nothing is sent before the host is allowed ──────────────────────────

    @Test
    fun `a host with no decision is not fetched at all`() = runBlocking {
        val outcome = sourceFor(RecordedDecisions()).load(URI.create("$baseUrl/avro.json"), reference())

        assertTrue(outcome is SourceLoadResult.AccessDecisionRequired)
        assertEquals(LOOPBACK, (outcome as SourceLoadResult.AccessDecisionRequired).host)
    }

    @Test
    fun `a denied host fails without a request`() = runBlocking {
        val decisions = RecordedDecisions().apply { deny(LOOPBACK) }

        val outcome = sourceFor(decisions).load(URI.create("$baseUrl/avro.json"), reference())

        assertTrue((outcome as SourceLoadResult.Failed).error is ReferenceError.HostNotAllowed)
    }

    // ── once it is allowed ──────────────────────────────────────────────────

    @Test
    fun `fetches the document and reports what the server said it is`() = runBlocking {
        val outcome = sourceFor(allowingLoopback()).load(URI.create("$baseUrl/avro.json"), reference())
        val document = (outcome as SourceLoadResult.Loaded).document

        assertEquals("application/vnd.apache.avro+json", document.mediaType)
        assertEquals(
            "the format follows from the media type, not from the .json in the path",
            DocumentFormat.AVRO_SCHEMA,
            FormatRegistry.DEFAULT.detect(document.uri, document.mediaType, document.text),
        )
    }

    @Test
    fun `reports the status of a response that is not a success`() = runBlocking {
        val outcome = sourceFor(allowingLoopback()).load(URI.create("$baseUrl/missing"), reference())
        val error = (outcome as SourceLoadResult.Failed).error as ReferenceError.HttpFailure

        assertEquals(404, error.statusCode)
    }

    @Test
    fun `abandons a document larger than the limit`() = runBlocking {
        val outcome = sourceFor(allowingLoopback(), ResolutionLimits(maxDocumentSizeBytes = 16 * 1024))
            .load(URI.create("$baseUrl/huge"), reference())

        assertTrue((outcome as SourceLoadResult.Failed).error is ReferenceError.SizeExceeded)
    }

    // ── redirects ───────────────────────────────────────────────────────────

    @Test
    fun `follows a redirect within the same host`() = runBlocking {
        val outcome = sourceFor(allowingLoopback()).load(URI.create("$baseUrl/redirect"), reference())

        assertEquals("$baseUrl/avro.json", (outcome as SourceLoadResult.Loaded).document.uri.toString())
    }

    @Test
    fun `asks again when a redirect leaves the allowed host`() = runBlocking {
        // Following redirects inside the client would check the allowlist once, against a URL that
        // is not the one finally fetched. Here every hop is a new question.
        val redirectingServer = HttpServer.create(InetSocketAddress(LOOPBACK, 0), 0)
        redirectingServer.createContext("/away") { exchange ->
            exchange.responseHeaders.add("Location", "http://localhost:${server.address.port}/avro.json")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        redirectingServer.start()

        try {
            val outcome = sourceFor(allowingLoopback()).load(
                URI.create("http://$LOOPBACK:${redirectingServer.address.port}/away"),
                reference(),
            )

            assertEquals("localhost", (outcome as SourceLoadResult.AccessDecisionRequired).host)
        } finally {
            redirectingServer.stop(0)
        }
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private fun sourceFor(
        accessPolicy: RemoteAccessPolicy,
        limits: ResolutionLimits = ResolutionLimits(),
    ) = HttpContentSource(httpClient, accessPolicy, limits, NoopDocumentCache)

    private fun allowingLoopback() = RecordedDecisions().apply { allow(LOOPBACK) }

    private fun reference() = ReferenceUri.parse("$baseUrl/avro.json")

    /** The decisions a user would have made, without any settings behind them. */
    private class RecordedDecisions : RemoteAccessPolicy {

        private val decisions = mutableMapOf<String, RemoteHostAccess>()

        override fun decisionFor(host: String): RemoteHostAccess? = decisions[host]
        override fun allow(host: String) { decisions[host] = RemoteHostAccess.ALLOWED }
        override fun deny(host: String) { decisions[host] = RemoteHostAccess.DENIED }
        override fun forget(host: String) { decisions.remove(host) }
        override fun decisions(): Map<String, RemoteHostAccess> = decisions.toMap()
    }

    private companion object {
        private const val LOOPBACK = "127.0.0.1"
    }
}

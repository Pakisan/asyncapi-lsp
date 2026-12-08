package com.asyncapi.lsp.reference

import com.asyncapi.lsp.documentpath.DocumentPath
import com.asyncapi.lsp.reference.cache.NoopDocumentCache
import com.asyncapi.lsp.reference.format.FormatRegistry
import com.asyncapi.lsp.reference.policy.RemoteAccessPolicy
import com.asyncapi.lsp.reference.policy.RemoteHostAccess
import com.asyncapi.lsp.reference.policy.ResolutionLimits
import com.asyncapi.lsp.reference.source.ContentSource
import com.asyncapi.lsp.reference.source.HttpContentSource
import com.asyncapi.lsp.reference.source.SourceDocument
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
 * One path, three ways of saying which document to walk it in.
 *
 * `#/some/path/inside` is a path and nothing else. What precedes it says only where to start:
 * nothing at all means the document the reference was written in, a file name means that file, a
 * URL means what is served there. The path itself is read by the same
 * [DocumentPath] the plugin uses to edit documents - `#/some/path/inside` *is* `$.some.path.inside`
 * - so a path means the same thing whichever of the three it follows, and whichever it follows it
 * may arrive at nothing, which is an ordinary answer rather than a breakage.
 *
 * @author Pavel Bodiachevskii
 */
class ReferenceFragmentPathTest {

    private lateinit var server: HttpServer
    private lateinit var baseUrl: String

    /** The same content, reachable in all three ways. */
    private val documentWithNestedPath = """
        {
          "some": {
            "path": {
              "inside": { "host": "localhost:9092", "protocol": "apache-kafka" }
            }
          }
        }
    """.trimIndent()

    @Before
    fun startServer() {
        server = HttpServer.create(InetSocketAddress(LOOPBACK, 0), 0)
        server.createContext("/dir/configs/servers/kafka.json") { exchange ->
            val body = documentWithNestedPath.toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        baseUrl = "http://$LOOPBACK:${server.address.port}"
    }

    @After
    fun stopServer() {
        server.stop(0)
    }

    // ── the path is read by the same parser, whichever document it walks ────

    @Test
    fun `the fragment is the document path the rest of the plugin uses`() {
        val expectedPath = DocumentPath.parse("${'$'}.some.path.inside")

        listOf(
            "#/some/path/inside",
            "file.yaml#/some/path/inside",
            "http://catalog.lo/dir/configs/servers/kafka.json#/some/path/inside",
        ).forEach { rawReference ->
            assertEquals(rawReference, expectedPath, ReferenceUri.parse(rawReference).fragmentPath)
        }
    }

    @Test
    fun `a path written for editing and a path written as a fragment are the same path`() {
        val path = DocumentPath.parse("${'$'}.some.path.inside")

        assertEquals("/some/path/inside", path.asJsonPointer())
        assertEquals(path, DocumentPath.ofJsonPointer(path.asJsonPointer()))
    }

    // ── each of the three forms walks it in its own document ────────────────

    @Test
    fun `walks the path in the current document`() = runBlocking {
        val resolved = resolve("#/some/path/inside") as ReferenceResolution.Resolved

        assertEquals("localhost:9092", resolved.content.tree?.get("host")?.asText())
        assertEquals(OPENED_DOCUMENT, resolved.document.uri.toString())
    }

    @Test
    fun `walks the path in a file`() = runBlocking {
        val resolved = resolve("nested.yaml#/some/path/inside") as ReferenceResolution.Resolved

        assertEquals("localhost:9092", resolved.content.tree?.get("host")?.asText())
        assertEquals("file:///project/nested.yaml", resolved.document.uri.toString())
    }

    @Test
    fun `walks the path in a document served over http`() = runBlocking {
        val resolved =
            resolve("$baseUrl/dir/configs/servers/kafka.json#/some/path/inside") as ReferenceResolution.Resolved

        assertEquals("localhost:9092", resolved.content.tree?.get("host")?.asText())
        assertEquals("$baseUrl/dir/configs/servers/kafka.json", resolved.document.uri.toString())
    }

    // ── and in each of them the path may arrive at nothing ──────────────────

    @Test
    fun `says the reference points to nothing when the path is not in the current document`() = runBlocking {
        val failed = resolve("#/some/path/missing") as ReferenceResolution.Failed
        val pointsToNothing = failed.error as ReferenceError.FragmentNotFound

        assertEquals(OPENED_DOCUMENT, pointsToNothing.uri.toString())
        assertEquals("as far as the path did lead", "/some/path", pointsToNothing.resolvedUpTo)
        assertEquals(listOf("inside"), pointsToNothing.availableKeys)
        assertTrue(pointsToNothing.presentableMessage, pointsToNothing.presentableMessage.contains("points to nothing"))
    }

    @Test
    fun `says the reference points to nothing when the path is not in the file`() = runBlocking {
        val failed = resolve("nested.yaml#/some/path/missing") as ReferenceResolution.Failed
        val pointsToNothing = failed.error as ReferenceError.FragmentNotFound

        assertEquals("file:///project/nested.yaml", pointsToNothing.uri.toString())
        assertEquals(listOf("inside"), pointsToNothing.availableKeys)
    }

    @Test
    fun `says the reference points to nothing when the path is not in the fetched document`() = runBlocking {
        val failed =
            resolve("$baseUrl/dir/configs/servers/kafka.json#/some/path/missing") as ReferenceResolution.Failed
        val pointsToNothing = failed.error as ReferenceError.FragmentNotFound

        assertEquals("$baseUrl/dir/configs/servers/kafka.json", pointsToNothing.uri.toString())
        assertEquals(listOf("inside"), pointsToNothing.availableKeys)
    }

    @Test
    fun `says where a path stopped when it stopped early`() = runBlocking {
        val failed = resolve("#/some/elsewhere/inside") as ReferenceResolution.Failed
        val pointsToNothing = failed.error as ReferenceError.FragmentNotFound

        assertEquals("/some", pointsToNothing.resolvedUpTo)
        assertEquals(listOf("path"), pointsToNothing.availableKeys)
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private suspend fun resolve(rawReference: String): ReferenceResolution {
        val documents = mapOf(
            OPENED_DOCUMENT to documentWithNestedPath,
            "file:///project/nested.yaml" to documentWithNestedPath,
        )

        val loader = SourceDocumentLoader(
            listOf(
                InMemoryFileSource(documents),
                HttpContentSource(
                    HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build(),
                    AllowingLoopback,
                    ResolutionLimits(),
                    NoopDocumentCache,
                ),
            ),
        )

        val openedDocumentUri = URI.create(OPENED_DOCUMENT)

        return DefaultReferenceResolver(loader).resolve(
            rawReference,
            ResolutionOrigin(
                baseUri = openedDocumentUri,
                baseDocument = lazy { parse(openedDocumentUri, documentWithNestedPath) },
            ),
        )
    }

    private class InMemoryFileSource(private val documents: Map<String, String>) : ContentSource {

        override val name: String = "In memory file"

        override fun supports(documentUri: URI): Boolean = documentUri.scheme == "file"

        override suspend fun load(documentUri: URI, reference: ReferenceUri): SourceLoadResult {
            val text = documents[documentUri.toString()]
                ?: return SourceLoadResult.Failed(ReferenceError.FileNotFound(documentUri.path, reference.raw))

            return SourceLoadResult.Loaded(SourceDocument(documentUri, text, mediaType = null))
        }
    }

    private object AllowingLoopback : RemoteAccessPolicy {
        override fun decisionFor(host: String): RemoteHostAccess = RemoteHostAccess.ALLOWED
        override fun allow(host: String) = Unit
        override fun deny(host: String) = Unit
        override fun forget(host: String) = Unit
        override fun decisions(): Map<String, RemoteHostAccess> = emptyMap()
    }

    private companion object {

        private const val LOOPBACK = "127.0.0.1"
        private const val OPENED_DOCUMENT = "file:///project/asyncapi.yaml"

        fun parse(uri: URI, text: String): ResolvedContent {
            val format = FormatRegistry.DEFAULT.detect(uri, null, text)
            return ResolvedContent(
                uri = uri,
                format = format,
                mediaType = null,
                text = text,
                tree = FormatRegistry.DEFAULT.codecFor(format).parse(text),
            )
        }
    }
}

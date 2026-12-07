package com.asyncapi.lsp.reference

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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient

/**
 * References that point at other references.
 *
 * A `$ref` whose target turns out to be another `$ref` is one reference written in two steps, not
 * two references: `#/myServers/amqp` names a server, and the document happens to say where that
 * server really lives rather than spelling it out. Stopping at the first step hands the caller a
 * reference object where a server was asked for, which is never what the author meant.
 *
 * This is deliberately different from a reference appearing *inside* the content - a message's
 * payload, a server's bindings. Those are separate references, resolved when the reader reaches
 * them, and following them here would drag whole trees of documents into a single click. The last
 * test in this class is what pins that distinction down.
 *
 * @author Pavel Bodiachevskii
 */
class ReferenceChainTest {

    private lateinit var server: HttpServer
    private lateinit var baseUrl: String

    /** The server the whole chain in both issues eventually arrives at. */
    private val amqpServerDocument = """
        {
          "x-asyncapi-server": "3.0.0",
          "host": "amqp://localhost:5672",
          "protocol": "amqp",
          "protocolVersion": "0-9-1",
          "bindings": { "amqp": { "bindingVersion": "0.3.0" } }
        }
    """.trimIndent()

    @Before
    fun startServer() {
        server = HttpServer.create(InetSocketAddress(LOOPBACK, 0), 0)
        server.start()
        baseUrl = "http://$LOOPBACK:${server.address.port}"

        serve("/servers/amqp.json", amqpServerDocument)
        serve(
            "/components.json",
            """{ "myServers": { "amqp": { "${'$'}ref": "$baseUrl/servers/amqp.json" } } }""",
        )
    }

    @After
    fun stopServer() {
        server.stop(0)
    }

    /**
     * Issue 1: a remote document whose fragment holds a reference to another remote document.
     *
     * `$ref: 'http://…/components.json#/myServers/amqp'`, where `#/myServers/amqp` is
     * `{ "$ref": "http://…/servers/amqp.json" }`.
     */
    @Test
    fun `follows a remote reference that points at another remote document`() = runBlocking {
        val resolved = resolve("$baseUrl/components.json#/myServers/amqp") as ReferenceResolution.Resolved

        assertEquals("amqp://localhost:5672", resolved.content.tree?.get("host")?.asText())
        assertEquals(
            "the reference the author wrote is what the UI still shows",
            "$baseUrl/components.json#/myServers/amqp",
            resolved.reference.raw,
        )
        assertEquals(
            "and the document is the one the chain ended in, so references inside it resolve there",
            "$baseUrl/servers/amqp.json",
            resolved.document.uri.toString(),
        )
    }

    /**
     * Issue 2: a local file whose fragment holds a reference to a remote document.
     *
     * `$ref: '../test/components.json#/myServers/amqp'`, where `#/myServers/amqp` is
     * `{ "$ref": "http://…/servers/amqp.json" }`.
     */
    @Test
    fun `follows a file reference that points at a remote document`() = runBlocking {
        val resolved = resolve("../test/components.json#/myServers/amqp") as ReferenceResolution.Resolved

        assertEquals("amqp://localhost:5672", resolved.content.tree?.get("host")?.asText())
        assertEquals("$baseUrl/servers/amqp.json", resolved.document.uri.toString())
    }

    /**
     * Issue 3: the reference found at the end of the first step is a *relative* path.
     *
     * `../test/components.json#/myServers/kafka` is `{ "$ref": "servers/apache-kafka.yaml" }`, and
     * that path is written in `components.json` - so it means `test/servers/apache-kafka.yaml`,
     * next to the document that names it, and not `current/servers/apache-kafka.yaml`, next to the
     * document the reader opened. Getting this wrong looks for a file that is not there.
     */
    @Test
    fun `follows a relative reference against the document that holds it, not the opened one`() = runBlocking {
        val resolved = resolve("../test/components.json#/myServers/kafka") as ReferenceResolution.Resolved

        assertEquals("localhost:9092", resolved.content.tree?.get("host")?.asText())
        assertEquals("apache-kafka", resolved.content.tree?.get("protocol")?.asText())
        assertEquals(
            "file:///project/test/servers/apache-kafka.yaml",
            resolved.document.uri.toString(),
        )
    }

    @Test
    fun `a relative chain that leaves no file to read reports the path it actually looked for`() = runBlocking {
        val failed = resolve("../test/components.json#/myServers/missingFile") as ReferenceResolution.Failed
        val notFound = failed.error as ReferenceError.FileNotFound

        assertEquals("/project/test/servers/nowhere.yaml", notFound.path)
    }

    // ── a reference met part way along the path, rather than at the end of it ───

    /**
     * The path is a path: a value it steps *through* may be a reference just as the value it ends
     * on may be.
     *
     * `#/byCatalog/kafka` finds `{ "$ref": "./catalog.json" }` at `byCatalog`, which means `kafka`
     * is to be looked for in that file. Reporting that `byCatalog` holds no `kafka` would describe
     * how the catalog stores its entries instead of answering what was asked.
     */
    @Test
    fun `follows a reference met part way along the path`() = runBlocking {
        val resolved = resolve("../test/components.json#/byCatalog/kafka") as ReferenceResolution.Resolved

        assertEquals("localhost:9092", resolved.content.tree?.get("host")?.asText())
        assertEquals("file:///project/test/catalog.json", resolved.document.uri.toString())
    }

    @Test
    fun `carries the rest of the path into a reference that already had a fragment`() = runBlocking {
        // `./nested-catalog.json#/all/servers` plus the `/kafka` that was left over.
        val resolved = resolve("../test/components.json#/byNestedCatalog/kafka") as ReferenceResolution.Resolved

        assertEquals("localhost:9092", resolved.content.tree?.get("host")?.asText())
    }

    @Test
    fun `follows a reference met part way along the path within the same document`() = runBlocking {
        val resolved = resolve("../test/components.json#/byLocalCatalog/kafka") as ReferenceResolution.Resolved

        assertEquals("localhost:9092", resolved.content.tree?.get("host")?.asText())
        assertEquals("file:///project/test/components.json", resolved.document.uri.toString())
    }

    @Test
    fun `reports what is missing in the document the path was followed into`() = runBlocking {
        val failed = resolve("../test/components.json#/byCatalog/nowhere") as ReferenceResolution.Failed
        val notFound = failed.error as ReferenceError.FragmentNotFound

        assertEquals(
            "the element is missing from the catalog, which is where it was looked for",
            "file:///project/test/catalog.json",
            notFound.uri.toString(),
        )
        assertEquals(listOf("kafka"), notFound.availableKeys)
    }

    @Test
    fun `a reference met part way along the path that leads back to itself is refused`() = runBlocking {
        val failed = resolve("../test/components.json#/byLoopingPath/kafka") as ReferenceResolution.Failed

        assertTrue(failed.error is ReferenceError.CircularReference)
    }

    @Test
    fun `follows a document that is nothing but a reference`() = runBlocking {
        val resolved = resolve("../test/whole-file-is-a-reference.json") as ReferenceResolution.Resolved

        assertEquals("localhost:9092", resolved.content.tree?.get("host")?.asText())
    }

    @Test
    fun `an element written out in full is resolved without following anything`() = runBlocking {
        // The `amqp1` case from the issue, which already worked: nothing to follow.
        val resolved = resolve("../test/components.json#/myServers/amqp1") as ReferenceResolution.Resolved

        assertEquals("v1.0", resolved.content.tree?.get("protocolVersion")?.asText())
        assertEquals(
            "file:///project/test/components.json",
            resolved.document.uri.toString(),
        )
    }

    @Test
    fun `follows a chain that stays inside one document`() = runBlocking {
        val resolved = resolve("../test/components.json#/myServers/indirect") as ReferenceResolution.Resolved

        assertEquals("v1.0", resolved.content.tree?.get("protocolVersion")?.asText())
    }

    @Test
    fun `follows a chain several documents long`() = runBlocking {
        val resolved = resolve("../test/components.json#/myServers/twoHops") as ReferenceResolution.Resolved

        assertEquals("amqp://localhost:5672", resolved.content.tree?.get("host")?.asText())
    }

    @Test
    fun `a chain that leads back to where it started is refused`() = runBlocking {
        val failed = resolve("../test/components.json#/myServers/loopingA") as ReferenceResolution.Failed

        assertTrue(failed.error is ReferenceError.CircularReference)
    }

    @Test
    fun `a chain that has to be fetched from a host with no decision stops to ask`() = runBlocking {
        val awaiting = resolve(
            rawReference = "../test/components.json#/myServers/amqp",
            accessPolicy = RecordedDecisions(),
        ) as ReferenceResolution.AwaitingAccessDecision

        // The question is about the host the chain arrived at, not about the file it started in.
        assertEquals(LOOPBACK, awaiting.host)
        assertEquals("$baseUrl/servers/amqp.json", awaiting.url.toString())
    }

    @Test
    fun `a reference inside the content is left for whoever reaches it`() = runBlocking {
        // `payload` holds a reference, but the message itself is not one. Following it here would
        // pull a whole tree of documents into one resolution; it is resolved when the reader opens
        // that node instead.
        val resolved = resolve("../test/components.json#/myMessages/withPayload") as ReferenceResolution.Resolved

        assertEquals("A message", resolved.content.tree?.get("title")?.asText())
        assertEquals(
            "the nested reference is still a reference, untouched",
            "$baseUrl/servers/amqp.json",
            resolved.content.tree?.get("payload")?.get("\$ref")?.asText(),
        )
        assertNull("and it has not been resolved into anything", resolved.content.tree?.get("payload")?.get("host"))
    }

    // ── the documents on disk ───────────────────────────────────────────────

    private fun fileDocuments(): Map<String, String> = mapOf(
        "file:///project/current/asyncapi.yaml" to """
            asyncapi: 3.0.0
        """.trimIndent(),
        "file:///project/test/components.json" to """
            {
              "myServers": {
                "amqp":     { "${'$'}ref": "$baseUrl/servers/amqp.json" },
                "kafka":    { "${'$'}ref": "servers/apache-kafka.yaml" },
                "missingFile": { "${'$'}ref": "servers/nowhere.yaml" },
                "amqp1":    {
                  "x-asyncapi-server": "3.0.0",
                  "host": "amqp://localhost:5672",
                  "protocol": "amqp",
                  "protocolVersion": "v1.0",
                  "bindings": { "amqp1": { "bindingVersion": "0.1.0" } }
                },
                "indirect": { "${'$'}ref": "#/myServers/amqp1" },
                "twoHops":  { "${'$'}ref": "./more.json#/relay" },
                "loopingA": { "${'$'}ref": "#/myServers/loopingB" },
                "loopingB": { "${'$'}ref": "#/myServers/loopingA" }
              },
              "byCatalog":       { "${'$'}ref": "./catalog.json" },
              "byNestedCatalog": { "${'$'}ref": "./nested-catalog.json#/all/servers" },
              "byLocalCatalog":  { "${'$'}ref": "#/localCatalog" },
              "byLoopingPath":   { "${'$'}ref": "#/byLoopingPath" },
              "localCatalog": {
                "kafka": { "host": "localhost:9092", "protocol": "apache-kafka" }
              },
              "myMessages": {
                "withPayload": {
                  "title": "A message",
                  "payload": { "${'$'}ref": "$baseUrl/servers/amqp.json" }
                }
              }
            }
        """.trimIndent(),
        "file:///project/test/more.json" to """
            { "relay": { "${'$'}ref": "$baseUrl/servers/amqp.json" } }
        """.trimIndent(),
        "file:///project/test/servers/apache-kafka.yaml" to """
            x-asyncapi-server: 3.0.0
            host: localhost:9092
            protocol: apache-kafka
            bindings:
              kafka:
                bindingVersion: 0.5.0
                schemaRegistryUrl: http://localhost:8081
                schemaRegistryVendor: confluent
        """.trimIndent(),
        "file:///project/test/catalog.json" to """
            { "kafka": { "host": "localhost:9092", "protocol": "apache-kafka" } }
        """.trimIndent(),
        "file:///project/test/nested-catalog.json" to """
            { "all": { "servers": { "kafka": { "host": "localhost:9092", "protocol": "apache-kafka" } } } }
        """.trimIndent(),
        "file:///project/test/whole-file-is-a-reference.json" to """
            { "${'$'}ref": "./catalog.json#/kafka" }
        """.trimIndent(),
    )

    // ── helpers ─────────────────────────────────────────────────────────────

    private suspend fun resolve(
        rawReference: String,
        accessPolicy: RemoteAccessPolicy = RecordedDecisions().apply { allow(LOOPBACK) },
    ): ReferenceResolution {
        val documents = fileDocuments()
        val loader = SourceDocumentLoader(
            listOf(
                InMemoryFileSource(documents),
                HttpContentSource(
                    HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build(),
                    accessPolicy,
                    ResolutionLimits(),
                    NoopDocumentCache,
                ),
            ),
        )

        val openedDocumentUri = URI.create("file:///project/current/asyncapi.yaml")
        val openedDocumentText = documents.getValue(openedDocumentUri.toString())

        return DefaultReferenceResolver(loader).resolve(
            rawReference,
            ResolutionOrigin(
                baseUri = openedDocumentUri,
                baseDocument = lazy { parse(openedDocumentUri, openedDocumentText) },
            ),
        )
    }

    /** Files, without a filesystem: what a `file:` source would return. */
    private class InMemoryFileSource(private val documents: Map<String, String>) : ContentSource {

        override val name: String = "In memory file"

        override fun supports(documentUri: URI): Boolean = documentUri.scheme == "file"

        override suspend fun load(documentUri: URI, reference: ReferenceUri): SourceLoadResult {
            val text = documents[documentUri.toString()]
                ?: return SourceLoadResult.Failed(
                    ReferenceError.FileNotFound(documentUri.path, reference.raw),
                )

            return SourceLoadResult.Loaded(SourceDocument(documentUri, text, mediaType = null))
        }
    }

    private class RecordedDecisions : RemoteAccessPolicy {

        private val decisions = mutableMapOf<String, RemoteHostAccess>()

        override fun decisionFor(host: String): RemoteHostAccess? = decisions[host]
        override fun allow(host: String) { decisions[host] = RemoteHostAccess.ALLOWED }
        override fun deny(host: String) { decisions[host] = RemoteHostAccess.DENIED }
        override fun forget(host: String) { decisions.remove(host) }
        override fun decisions(): Map<String, RemoteHostAccess> = decisions.toMap()
    }

    private fun serve(path: String, body: String) {
        server.createContext(path) { exchange ->
            val bytes = body.toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
    }

    private companion object {

        private const val LOOPBACK = "127.0.0.1"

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

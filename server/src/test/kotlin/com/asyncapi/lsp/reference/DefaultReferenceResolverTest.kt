package com.asyncapi.lsp.reference

import com.asyncapi.lsp.reference.format.FormatRegistry
import com.asyncapi.lsp.reference.policy.ResolutionLimits
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI
import java.util.concurrent.atomic.AtomicInteger

/**
 * The resolution chain, from a `$ref` to content or to a reason it produced none.
 *
 * Pure unit tests: documents are served by [FakeDocumentLoader] rather than by the filesystem or a
 * server, because what is under test here is the chain, not the ways of reaching a document.
 *
 * @author Pavel Bodiachevskii
 */
class DefaultReferenceResolverTest {

    private val mainDocument = """
        components:
          messages:
            myMessage:
              title: My message
    """.trimIndent()

    private val messagesDocument = """
        myMessage:
          title: Shared message
    """.trimIndent()

    /**
     * Lives in a directory of its own, so that a relative reference written inside it can only
     * resolve if it is resolved against *it* rather than against the opened document.
     */
    private val nestedMessagesDocument = """
        myMessage:
          title: Nested message
    """.trimIndent()

    private val nestedAddressDocument = """
        title: Nested address
    """.trimIndent()

    private val mainUri = URI.create("file:///opt/schemas/main.yaml")

    private val loader = FakeDocumentLoader(
        mapOf(
            "file:///opt/schemas/main.yaml" to mainDocument,
            "file:///opt/schemas/messages.yaml" to messagesDocument,
            "file:///opt/schemas/shared/messages.yaml" to nestedMessagesDocument,
            "file:///opt/schemas/shared/address.yaml" to nestedAddressDocument,
        ),
    )

    private val resolver = DefaultReferenceResolver(loader, limits = ResolutionLimits(maxDepth = 3))

    private val origin = documentAt(mainUri, mainDocument)

    // ── the happy paths ─────────────────────────────────────────────────────

    @Test
    fun `resolves a local reference without loading anything`() = runBlocking {
        val resolved = resolver.resolve("#/components/messages/myMessage", origin) as ReferenceResolution.Resolved

        assertEquals("My message", resolved.content.tree?.get("title")?.asText())
        assertEquals("a local reference reads the document it was written in", 0, loader.loadCount.get())
    }

    @Test
    fun `resolves a relative file reference with a fragment`() = runBlocking {
        val resolved = resolver.resolve("./messages.yaml#/myMessage", origin) as ReferenceResolution.Resolved

        assertEquals("Shared message", resolved.content.tree?.get("title")?.asText())
    }

    @Test
    fun `resolves a reference to a whole document`() = runBlocking {
        val resolved = resolver.resolve("./messages.yaml", origin) as ReferenceResolution.Resolved

        assertEquals("Shared message", resolved.content.tree?.get("myMessage")?.get("title")?.asText())
    }

    @Test
    fun `reports the whole document alongside the fragment it selected`() = runBlocking {
        val resolved = resolver.resolve("./messages.yaml#/myMessage", origin) as ReferenceResolution.Resolved

        assertEquals("the content is the fragment", "Shared message", resolved.content.tree?.get("title")?.asText())
        assertEquals(
            "the document is the whole file, which is what a reference inside it addresses",
            "Shared message",
            resolved.document.tree?.get("myMessage")?.get("title")?.asText(),
        )
    }

    @Test
    fun `a relative reference inside a referenced document is resolved next to that document`() = runBlocking {
        val outer = resolver.resolve("./shared/messages.yaml#/myMessage", origin) as ReferenceResolution.Resolved
        val insideSharedMessages = origin.descendInto(
            identity = ReferenceIdentity.of(origin.baseUri, outer.reference),
            referencedDocument = outer.document,
        )

        // `./address.yaml` written inside shared/messages.yaml means shared/address.yaml. Resolved
        // against the opened document it would mean /opt/schemas/address.yaml, which does not exist.
        val inner = resolver.resolve("./address.yaml", insideSharedMessages) as ReferenceResolution.Resolved

        assertEquals("Nested address", inner.content.tree?.get("title")?.asText())
    }

    @Test
    fun `a local reference inside a referenced document addresses that document`() = runBlocking {
        val outer = resolver.resolve("./shared/messages.yaml", origin) as ReferenceResolution.Resolved
        val insideSharedMessages = origin.descendInto(
            identity = ReferenceIdentity.of(origin.baseUri, outer.reference),
            referencedDocument = outer.document,
        )

        // The same text as a reference in the opened document, meaning a different document's root.
        val inner = resolver.resolve("#/myMessage", insideSharedMessages) as ReferenceResolution.Resolved

        assertEquals("Nested message", inner.content.tree?.get("title")?.asText())
    }

    @Test
    fun `a reference that leads back to the fragment it was written in is a cycle`() = runBlocking {
        val outer = resolver.resolve("./shared/messages.yaml#/myMessage", origin) as ReferenceResolution.Resolved
        val insideMyMessage = origin.descendInto(
            identity = ReferenceIdentity.of(origin.baseUri, outer.reference),
            referencedDocument = outer.document,
        )

        val failed = resolver.resolve("#/myMessage", insideMyMessage) as ReferenceResolution.Failed

        assertTrue(failed.error is ReferenceError.CircularReference)
    }

    // ── the failures, each with its own type ────────────────────────────────

    @Test
    fun `a local element that is not there fails as a missing fragment`() = runBlocking {
        val failed = resolver.resolve("#/components/messages/nope", origin) as ReferenceResolution.Failed

        assertTrue(failed.error is ReferenceError.FragmentNotFound)
    }

    @Test
    fun `a missing file fails as a missing file`() = runBlocking {
        val failed = resolver.resolve("./missing.yaml", origin) as ReferenceResolution.Failed

        assertTrue(failed.error is ReferenceError.FileNotFound)
    }

    @Test
    fun `a scheme nothing can load fails as a malformed reference`() = runBlocking {
        val failed = resolver.resolve("ftp://mycatalog.lo/a.json", origin) as ReferenceResolution.Failed

        assertTrue(failed.error is ReferenceError.MalformedReference)
    }

    @Test
    fun `a reference leading back where it came from is refused, and names the loop`() = runBlocking {
        val alreadyFollowed = ReferenceIdentity.of(mainUri, ReferenceUri.parse("#/components/messages/myMessage"))
        val loopingOrigin = ResolutionOrigin(mainUri, origin.baseDocument, listOf(alreadyFollowed))

        val failed = resolver.resolve("#/components/messages/myMessage", loopingOrigin) as ReferenceResolution.Failed
        val circular = failed.error as ReferenceError.CircularReference

        assertEquals("the whole path is reported, not just the last step", 2, circular.chain.size)
    }

    @Test
    fun `a chain longer than the limit is refused`() = runBlocking {
        val deepOrigin = ResolutionOrigin(
            baseUri = mainUri,
            baseDocument = origin.baseDocument,
            chain = List(3) { ReferenceIdentity(URI.create("file:///opt/schemas/$it.yaml"), "") },
        )

        val failed = resolver.resolve("./messages.yaml", deepOrigin) as ReferenceResolution.Failed

        assertTrue(failed.error is ReferenceError.DepthExceeded)
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    /** Describes an already known document to the resolver, the way a panel does. */
    private fun documentAt(uri: URI, text: String): ResolutionOrigin = ResolutionOrigin(
        baseUri = uri,
        baseDocument = lazy { parse(uri, text) },
    )

    private class FakeDocumentLoader(private val documents: Map<String, String>) : DocumentLoader {

        val loadCount = AtomicInteger()

        override suspend fun load(documentUri: URI, reference: ReferenceUri): DocumentLoadOutcome {
            loadCount.incrementAndGet()
            val text = documents[documentUri.toString()]
                ?: return DocumentLoadOutcome.Failed(
                    ReferenceError.FileNotFound(documentUri.path, reference.raw),
                )

            return DocumentLoadOutcome.Loaded(parse(documentUri, text))
        }
    }

    private companion object {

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

package com.asyncapi.lsp.reference

import com.asyncapi.lsp.reference.format.DocumentFormat
import com.asyncapi.lsp.reference.format.FormatRegistry
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI
import java.util.concurrent.atomic.AtomicInteger

/**
 * Collapsing concurrent requests for one document into a single load.
 *
 * @author Pavel Bodiachevskii
 */
class CoalescingDocumentLoaderTest {

    private val documentUri = URI.create("https://mycatalog.lo/components.json")
    private val reference = ReferenceUri.parse("https://mycatalog.lo/components.json")

    @Test
    fun `overlapping requests share one load`() = runBlocking {
        val slowLoader = SlowLoader()
        val loader = CoalescingDocumentLoader(slowLoader, this)

        val outcomes = (1..10).map { async { loader.load(documentUri, reference) } }.awaitAll()

        assertEquals("a document named ten times is fetched once", 1, slowLoader.loadCount.get())
        assertTrue("every caller still gets the content", outcomes.all { it is DocumentLoadOutcome.Loaded })
    }

    @Test
    fun `a request made after the first has finished loads again`() = runBlocking {
        val slowLoader = SlowLoader()
        val loader = CoalescingDocumentLoader(slowLoader, this)

        loader.load(documentUri, reference)
        loader.load(documentUri, reference)

        // Coalescing collapses requests that overlap in time; remembering them between requests is
        // a cache's job, and the cache is deliberately not in this class.
        assertEquals(2, slowLoader.loadCount.get())
    }

    private class SlowLoader : DocumentLoader {

        val loadCount = AtomicInteger()

        override suspend fun load(documentUri: URI, reference: ReferenceUri): DocumentLoadOutcome {
            loadCount.incrementAndGet()
            // Long enough that the other callers are certain to arrive while this one is running.
            delay(120)

            return DocumentLoadOutcome.Loaded(
                ResolvedContent(
                    uri = documentUri,
                    format = DocumentFormat.JSON,
                    mediaType = "application/json",
                    text = "{}",
                    tree = FormatRegistry.DEFAULT.codecFor(DocumentFormat.JSON).parse("{}"),
                ),
            )
        }
    }
}

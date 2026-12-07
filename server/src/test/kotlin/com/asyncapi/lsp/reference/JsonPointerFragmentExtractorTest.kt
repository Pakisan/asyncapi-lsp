package com.asyncapi.lsp.reference

import com.asyncapi.lsp.reference.format.DocumentFormat
import com.asyncapi.lsp.reference.format.FormatRegistry
import com.asyncapi.lsp.reference.fragment.FragmentExtraction
import com.asyncapi.lsp.reference.fragment.FragmentExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI

/**
 * Addressing one element inside a resolved document. Pure unit tests - no IDE fixture involved.
 *
 * @author Pavel Bodiachevskii
 */
class JsonPointerFragmentExtractorTest {

    private val documentText = """
        components:
          messages:
            myMessage:
              title: My message
          servers:
            - url: one.lo
            - url: two.lo
          numeric:
            "0": zero key
    """.trimIndent()

    private val codec = FormatRegistry.DEFAULT.codecFor(DocumentFormat.YAML)

    private val document = ResolvedContent(
        uri = URI.create("file:///opt/schemas/m.yaml"),
        format = DocumentFormat.YAML,
        mediaType = null,
        text = documentText,
        tree = codec.parse(documentText),
    )

    private fun extract(rawReference: String): FragmentExtraction =
        FragmentExtractor.forFormat(document.format)
            .extract(document, ReferenceUri.parse(rawReference), codec)

    @Test
    fun `finds an object`() {
        val extracted = extract("#/components/messages/myMessage") as FragmentExtraction.Extracted

        assertEquals("My message", extracted.content.tree?.get("title")?.asText())
        assertTrue(
            "the fragment reads like the document it came from",
            extracted.content.text.contains("title: My message"),
        )
    }

    @Test
    fun `indexes an array`() {
        // The previous implementation walked the pointer with `get(String)`, so no array element
        // was reachable at all.
        val extracted = extract("#/components/servers/1") as FragmentExtraction.Extracted

        assertEquals("two.lo", extracted.content.tree?.get("url")?.asText())
    }

    @Test
    fun `finds an object key that looks like an index`() {
        val extracted = extract("#/components/numeric/0") as FragmentExtraction.Extracted

        assertEquals("zero key", extracted.content.tree?.asText())
    }

    @Test
    fun `says how far it got and what was there`() {
        val failed = extract("#/components/messages/missing") as FragmentExtraction.Failed
        val error = failed.error as ReferenceError.FragmentNotFound

        assertEquals("/components/messages", error.resolvedUpTo)
        assertEquals(listOf("myMessage"), error.availableKeys)
    }

    @Test
    fun `refuses a fragment into a format that cannot address one`() {
        val xmlDocument = ResolvedContent(
            uri = URI.create("file:///opt/schemas/m.xml"),
            format = DocumentFormat.XML,
            mediaType = null,
            text = "<note><to>you</to></note>",
            tree = null,
        )

        val outcome = FragmentExtractor.forFormat(DocumentFormat.XML).extract(
            xmlDocument,
            ReferenceUri.parse("m.xml#/note/to"),
            FormatRegistry.DEFAULT.codecFor(DocumentFormat.XML),
        )

        assertTrue(
            "an XML document resolves, but a pointer into it does not",
            (outcome as FragmentExtraction.Failed).error is ReferenceError.FragmentNotSupported,
        )
    }
}

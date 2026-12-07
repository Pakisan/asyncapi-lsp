package com.asyncapi.lsp.reference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.net.URI

/**
 * Working out which document a reference names. Pure unit tests - no IDE fixture involved.
 *
 * @author Pavel Bodiachevskii
 */
class ReferenceLocationsTest {

    private val fileBase = URI.create("file:///opt/schemas/main.yaml")
    private val urlBase = URI.create("https://mycatalog.lo/v1/main.yaml")

    private fun resolve(base: URI, rawReference: String): URI =
        ReferenceLocations.documentUriOf(base, ReferenceUri.parse(rawReference))

    // ── a document on disk ──────────────────────────────────────────────────

    @Test
    fun `resolves a relative path next to the file, not under it`() {
        assertEquals(
            URI.create("file:///opt/schemas/messages.yaml"),
            resolve(fileBase, "./messages.yaml#/myMessage"),
        )
    }

    @Test
    fun `resolves a path that walks up`() {
        assertEquals(
            URI.create("file:///opt/shared/messages.yaml"),
            resolve(fileBase, "../shared/messages.yaml"),
        )
    }

    @Test
    fun `resolves a bare file name`() {
        assertEquals(URI.create("file:///opt/schemas/messages.avsc"), resolve(fileBase, "messages.avsc"))
    }

    @Test
    fun `keeps an absolute path absolute`() {
        assertEquals(URI.create("file:///etc/schemas/m.yaml"), resolve(fileBase, "/etc/schemas/m.yaml"))
    }

    @Test
    fun `a local reference names the document it was written in`() {
        assertEquals(fileBase, resolve(fileBase, "#/components/messages/myMessage"))
    }

    // ── a document that was downloaded ──────────────────────────────────────

    @Test
    fun `a relative path inside a downloaded document is itself remote`() {
        // The same reference text means a file in one document and a URL in another. This is why
        // the source is chosen from the resolved URI and not from how the reference was written.
        assertEquals(
            URI.create("https://mycatalog.lo/v1/messages.yaml"),
            resolve(urlBase, "./messages.yaml#/x"),
        )
    }

    @Test
    fun `walks up a url path`() {
        assertEquals(URI.create("https://mycatalog.lo/shared/m.yaml"), resolve(urlBase, "../shared/m.yaml"))
    }

    @Test
    fun `escapes a space rather than failing`() {
        assertEquals(
            URI.create("https://mycatalog.lo/v1/my%20messages.yaml"),
            resolve(urlBase, "./my messages.yaml"),
        )
    }

    @Test
    fun `an absolute url ignores the base`() {
        assertEquals(URI.create("https://other.lo/a.json"), resolve(urlBase, "https://other.lo/a.json#/x"))
    }

    // ── identity ────────────────────────────────────────────────────────────

    @Test
    fun `two spellings of one element have one identity`() {
        assertEquals(
            ReferenceIdentity.of(fileBase, ReferenceUri.parse("../shared/m.yaml#/a")),
            ReferenceIdentity.of(
                URI.create("file:///opt/other/x.yaml"),
                ReferenceUri.parse("/opt/shared/m.yaml#/a"),
            ),
        )
    }

    @Test
    fun `the same relative path in two directories is two elements`() {
        assertNotEquals(
            ReferenceIdentity.of(fileBase, ReferenceUri.parse("./m.yaml")),
            ReferenceIdentity.of(URI.create("file:///opt/other/x.yaml"), ReferenceUri.parse("./m.yaml")),
        )
    }
}

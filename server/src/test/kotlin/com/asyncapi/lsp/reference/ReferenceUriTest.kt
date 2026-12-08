package com.asyncapi.lsp.reference

import com.asyncapi.lsp.documentpath.PathSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reading a `$ref` into its parts. Pure unit tests - no IDE fixture involved.
 *
 * @author Pavel Bodiachevskii
 */
class ReferenceUriTest {

    // ── local references ────────────────────────────────────────────────────

    @Test
    fun `reads a local reference`() {
        val reference = ReferenceUri.parse("#/components/messages/myMessage")

        assertEquals(ReferenceKind.LOCAL, reference.kind)
        assertNull(reference.location)
        assertEquals("/components/messages/myMessage", reference.fragment)
        assertTrue(reference.addressesFragment)
    }

    @Test
    fun `a bare hash addresses the whole current document`() {
        listOf("#", "#/").forEach { rawReference ->
            val reference = ReferenceUri.parse(rawReference)

            assertEquals(ReferenceKind.LOCAL, reference.kind)
            assertNull("location of '$rawReference'", reference.location)
        }
        assertFalse(ReferenceUri.parse("#").addressesFragment)
    }

    @Test
    fun `reads an array index in a local pointer`() {
        val reference = ReferenceUri.parse("#/servers/0")

        assertEquals(
            listOf(PathSegment.Field("servers"), PathSegment.Index(0)),
            reference.fragmentPath?.segments,
        )
    }

    @Test
    fun `unescapes json pointer escapes`() {
        val reference = ReferenceUri.parse("#/channels/user~1signed~0up")

        assertEquals(
            listOf(PathSegment.Field("channels"), PathSegment.Field("user/signed~up")),
            reference.fragmentPath?.segments,
        )
    }

    // ── file references ─────────────────────────────────────────────────────

    @Test
    fun `reads a relative file reference`() {
        listOf("./message.json", "../shared/message.yaml", "message.yaml").forEach { rawReference ->
            assertEquals("kind of '$rawReference'", ReferenceKind.FILE, ReferenceUri.parse(rawReference).kind)
        }
    }

    @Test
    fun `reads a bare file name with an unfamiliar extension`() {
        // The previous implementation required a slash or a known extension, so neither of these
        // was recognised as a file at all.
        listOf("message.avsc", "schema.xsd", "components").forEach { rawReference ->
            assertEquals("kind of '$rawReference'", ReferenceKind.FILE, ReferenceUri.parse(rawReference).kind)
        }
    }

    @Test
    fun `reads an absolute file reference with a fragment`() {
        val reference = ReferenceUri.parse("/opt/schemas/message.yaml#/components/messages/myMessage")

        assertEquals(ReferenceKind.FILE, reference.kind)
        assertEquals("/opt/schemas/message.yaml", reference.location)
        assertEquals("/components/messages/myMessage", reference.fragment)
    }

    @Test
    fun `reads a windows path as a file rather than as a uri scheme`() {
        val reference = ReferenceUri.parse("""C:\schemas\message.yaml""")

        assertEquals(ReferenceKind.FILE, reference.kind)
        assertEquals("""C:\schemas\message.yaml""", reference.location)
    }

    @Test
    fun `reads a file uri`() {
        assertEquals(ReferenceKind.FILE, ReferenceUri.parse("file:///opt/schemas/message.yaml").kind)
    }

    // ── remote references ───────────────────────────────────────────────────

    @Test
    fun `reads a remote reference with a fragment`() {
        val reference = ReferenceUri.parse("https://mycatalog.lo/components.json#/messages/myMessage")

        assertEquals(ReferenceKind.REMOTE, reference.kind)
        assertEquals("https://mycatalog.lo/components.json", reference.location)
        assertEquals("/messages/myMessage", reference.fragment)
    }

    @Test
    fun `reads a remote reference written with an uppercase scheme`() {
        assertEquals(ReferenceKind.REMOTE, ReferenceUri.parse("HTTPS://mycatalog.lo/x.json").kind)
    }

    // ── fragments are percent decoded ───────────────────────────────────────

    @Test
    fun `decodes percent escapes in a fragment`() {
        val reference = ReferenceUri.parse("https://mycatalog.lo/c.json#/messages/my%20message")

        assertEquals("/messages/my message", reference.fragment)
    }

    @Test
    fun `keeps a plus sign in a fragment`() {
        // URLDecoder would turn this into a space; a URI fragment does not work that way.
        assertEquals("/messages/order+created", ReferenceUri.parse("#/messages/order+created").fragment)
    }

    @Test
    fun `passes a malformed percent escape through untouched`() {
        assertEquals("/messages/100%", ReferenceUri.parse("#/messages/100%").fragment)
    }

    @Test
    fun `decodes a multi byte percent escape`() {
        assertEquals("/messages/ä", ReferenceUri.parse("#/messages/%C3%A4").fragment)
    }

    // ── references that cannot be read ──────────────────────────────────────

    @Test
    fun `refuses an empty reference`() {
        assertThrows(ReferenceUriSyntaxException::class.java) { ReferenceUri.parse("   ") }
    }

    @Test
    fun `refuses a scheme nothing can load`() {
        val failure = assertThrows(ReferenceUriSyntaxException::class.java) {
            ReferenceUri.parse("ftp://mycatalog.lo/components.json")
        }

        assertTrue(failure.reason, failure.reason.contains("ftp"))
    }

    @Test
    fun `answers null instead of throwing when asked to`() {
        assertNull(ReferenceUri.parseOrNull(""))
    }
}

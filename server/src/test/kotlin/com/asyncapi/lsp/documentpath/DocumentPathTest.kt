package com.asyncapi.lsp.documentpath

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parsing, rendering and building of [DocumentPath]. Pure unit tests - no PSI and
 * no IDE fixture involved.
 *
 * @author Pavel Bodiachevskii
 */
class DocumentPathTest {

    private fun field(name: String) = PathSegment.Field(name)

    private fun index(position: Int) = PathSegment.Index(position)

    // ── JSON Pointer: the form a $ref fragment uses ──────────────────────────

    @Test
    fun `writes a path as the json pointer a ref fragment uses`() {
        assertEquals("/some/path/inside", DocumentPath.parse("$.some.path.inside").asJsonPointer())
        assertEquals("/servers/0/url", DocumentPath.parse("$.servers[0].url").asJsonPointer())
        assertEquals("", DocumentPath.ROOT.asJsonPointer())
    }

    @Test
    fun `escapes the characters a json pointer reserves`() {
        assertEquals("/user~1signed~0up", DocumentPath.of(field("user/signed~up")).asJsonPointer())
    }

    @Test
    fun `round trips through a json pointer`() {
        listOf(
            DocumentPath.parse("$.some.path.inside"),
            DocumentPath.parse("$.servers[0].url"),
            DocumentPath.of(field("user/signed~up")),
            DocumentPath.ROOT,
        ).forEach { path ->
            assertEquals(path.expression(), path, DocumentPath.ofJsonPointer(path.asJsonPointer()))
        }
    }

    // ── parsing: the shapes from the specification ───────────────────────────

    @Test
    fun `parses the root`() {
        assertEquals(DocumentPath.ROOT, DocumentPath.parse("$"))
        assertEquals(DocumentPath.ROOT, DocumentPath.parse(""))
    }

    @Test
    fun `parses a root level field`() {
        assertEquals(listOf(field("asyncapi")), DocumentPath.parse("$.asyncapi").segments)
    }

    @Test
    fun `parses a nested field`() {
        assertEquals(listOf(field("info"), field("title")), DocumentPath.parse("$.info.title").segments)
    }

    @Test
    fun `parses an array element`() {
        assertEquals(
            listOf(field("servers"), field("kafka"), field("tags"), index(0)),
            DocumentPath.parse("$.servers.kafka.tags[0]").segments,
        )
    }

    @Test
    fun `parses a field of an array element`() {
        assertEquals(
            listOf(field("servers"), field("kafka"), field("tags"), index(0), field("name")),
            DocumentPath.parse("$.servers.kafka.tags[0].name").segments,
        )
    }

    @Test
    fun `parses consecutive array indices`() {
        assertEquals(
            listOf(field("matrix"), index(1), index(2)),
            DocumentPath.parse("$.matrix[1][2]").segments,
        )
    }

    @Test
    fun `parses an expression without the root marker`() {
        assertEquals(listOf(field("info"), field("title")), DocumentPath.parse("info.title").segments)
    }

    // ── parsing: keys that need the character set or quoting ─────────────────

    @Test
    fun `parses a channel address with slashes and parameters`() {
        assertEquals(
            listOf(field("channels"), field("user/{userId}/signedup")),
            DocumentPath.parse("$.channels.user/{userId}/signedup").segments,
        )
    }

    @Test
    fun `parses a numeric field name as a field and not as an index`() {
        val path = DocumentPath.parse("$.statusCodes.200")
        assertEquals(listOf(field("statusCodes"), field("200")), path.segments)
    }

    @Test
    fun `parses a quoted key containing dots`() {
        assertEquals(
            listOf(field("channels"), field("user.signed.up")),
            DocumentPath.parse("$.channels['user.signed.up']").segments,
        )
    }

    @Test
    fun `parses a quoted key containing a slash and a space`() {
        assertEquals(
            listOf(field("components"), field("application/json v2")),
            DocumentPath.parse("$.components['application/json v2']").segments,
        )
    }

    @Test
    fun `parses a quoted key containing an escaped quote`() {
        assertEquals(listOf(field("it's")), DocumentPath.parse("""$['it\'s']""").segments)
    }

    @Test
    fun `parses a quoted numeric key as a field`() {
        assertEquals(listOf(field("200")), DocumentPath.parse("$['200']").segments)
    }

    // ── parsing: malformed expressions ───────────────────────────────────────

    @Test
    fun `rejects a trailing separator`() {
        val failure = assertThrows(DocumentPathSyntaxException::class.java) { DocumentPath.parse("$.info.") }
        assertTrue(failure.message!!.contains("Expected a field name"))
    }

    @Test
    fun `rejects an unterminated bracket`() {
        assertThrows(DocumentPathSyntaxException::class.java) { DocumentPath.parse("$.tags[0") }
    }

    @Test
    fun `rejects an unterminated quoted field name`() {
        assertThrows(DocumentPathSyntaxException::class.java) { DocumentPath.parse("$.channels['user") }
    }

    @Test
    fun `rejects an empty bracket`() {
        assertThrows(DocumentPathSyntaxException::class.java) { DocumentPath.parse("$.tags[]") }
    }

    @Test
    fun `rejects a negative array index`() {
        assertThrows(DocumentPathSyntaxException::class.java) { DocumentPath.parse("$.tags[-1]") }
    }

    @Test
    fun `rejects a step that is neither a separator nor a bracket`() {
        assertThrows(DocumentPathSyntaxException::class.java) { DocumentPath.parse("$.info!title") }
    }

    @Test
    fun `reports the position of the problem`() {
        val failure = assertThrows(DocumentPathSyntaxException::class.java) { DocumentPath.parse("$.info.") }
        assertEquals("$.info.", failure.expression)
        assertEquals(7, failure.position)
    }

    @Test
    fun `parseOrNull answers null instead of throwing`() {
        assertNull(DocumentPath.parseOrNull("$.tags["))
        assertEquals(DocumentPath.ofFields("info"), DocumentPath.parseOrNull("$.info"))
    }

    // ── rendering ────────────────────────────────────────────────────────────

    @Test
    fun `renders the root`() {
        assertEquals("$", DocumentPath.ROOT.expression())
    }

    @Test
    fun `renders fields and indices`() {
        val path = DocumentPath.ofFields("servers", "kafka", "tags").element(0).field("name")
        assertEquals("$.servers.kafka.tags[0].name", path.expression())
    }

    @Test
    fun `quotes only the names that need it`() {
        assertEquals("$.channels['user.signed.up']", DocumentPath.ofFields("channels", "user.signed.up").expression())
        assertEquals("$.channels.user/{id}", DocumentPath.ofFields("channels", "user/{id}").expression())
    }

    @Test
    fun `every path survives a render and parse round trip`() {
        val paths = listOf(
            DocumentPath.ROOT,
            DocumentPath.ofFields("asyncapi"),
            DocumentPath.ofFields("info", "title"),
            DocumentPath.ofFields("servers", "kafka", "tags").element(0).field("name"),
            DocumentPath.ofFields("channels", "user.signed.up"),
            DocumentPath.ofFields("channels", "user/{userId}/signedup"),
            DocumentPath.ofFields("statusCodes", "200"),
            DocumentPath.ofFields("weird", "it's"),
            DocumentPath.ofFields("weird", "back\\slash"),
            DocumentPath.ofFields("weird", "with space"),
        )
        paths.forEach { path ->
            assertEquals(
                "round trip of ${path.expression()}",
                path,
                DocumentPath.parse(path.expression()),
            )
        }
    }

    // ── building and navigating ──────────────────────────────────────────────

    @Test
    fun `of builds a path without interpreting the key text`() {
        val path = DocumentPath.of(field("channels"), field("a.b[0]"))
        assertEquals(listOf(field("channels"), field("a.b[0]")), path.segments)
        assertEquals(path, DocumentPath.parse(path.expression()))
    }

    @Test
    fun `parent drops the last segment`() {
        assertEquals(
            DocumentPath.ofFields("servers", "kafka", "tags"),
            DocumentPath.parse("$.servers.kafka.tags[0]").parent,
        )
    }

    @Test
    fun `parent of the root is the root`() {
        assertTrue(DocumentPath.ROOT.parent.isRoot)
    }

    @Test
    fun `last segment tells a field from an index`() {
        assertEquals(index(0), DocumentPath.parse("$.tags[0]").lastSegment)
        assertEquals(field("tags"), DocumentPath.parse("$.tags").lastSegment)
        assertNull(DocumentPath.ROOT.lastSegment)
    }

    @Test
    fun `resolve appends every segment of the other path`() {
        val base = DocumentPath.ofFields("components", "servers")
        val relative = DocumentPath.ofFields("kafka", "protocol")
        assertEquals(DocumentPath.parse("$.components.servers.kafka.protocol"), base.resolve(relative))
    }

    // ── JSON Pointer fragments carried by $ref ───────────────────────────────

    @Test
    fun `reads a reference fragment as a path`() {
        assertEquals(
            DocumentPath.ofFields("kafka"),
            DocumentPath.ofJsonPointer("/asyncapi/v3/servers.json#/kafka"),
        )
    }

    @Test
    fun `reads a bare fragment and a fragment without the hash`() {
        assertEquals(DocumentPath.ofFields("components", "messages"), DocumentPath.ofJsonPointer("#/components/messages"))
        assertEquals(DocumentPath.ofFields("components", "messages"), DocumentPath.ofJsonPointer("/components/messages"))
    }

    @Test
    fun `reads a numeric pointer step as an array index`() {
        assertEquals(
            DocumentPath.ofFields("kafka", "security").element(0),
            DocumentPath.ofJsonPointer("#/kafka/security/0"),
        )
    }

    @Test
    fun `unescapes the pointer escape sequences`() {
        assertEquals(
            DocumentPath.ofFields("channels", "user/signedup"),
            DocumentPath.ofJsonPointer("#/channels/user~1signedup"),
        )
        assertEquals(DocumentPath.ofFields("a~b"), DocumentPath.ofJsonPointer("#/a~0b"))
    }

    @Test
    fun `reads a whole file reference as the root`() {
        assertEquals(DocumentPath.ROOT, DocumentPath.ofJsonPointer("./servers.json#/"))
        assertEquals(DocumentPath.ROOT, DocumentPath.ofJsonPointer("#"))
    }
}

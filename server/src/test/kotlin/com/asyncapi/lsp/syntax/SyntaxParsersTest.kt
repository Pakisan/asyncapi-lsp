package com.asyncapi.lsp.syntax

import com.asyncapi.lsp.documentpath.DocumentPath
import com.asyncapi.lsp.reference.format.DocumentFormat
import com.asyncapi.lsp.semantics.RefKinds
import com.asyncapi.lsp.spec.ObjectKind
import com.asyncapi.lsp.workspace.ParsedDocument
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class SyntaxParsersTest {

    private fun json(text: String) = ParsedDocument("file:///t.json", 1, text)
    private fun yaml(text: String) = ParsedDocument("file:///t.yaml", 1, text)
    private fun ParsedDocument.at(pointer: String) = nodeAtPointer(pointer)

    @Test
    fun `JSON nodes carry exact UTF-16 ranges and pointers`() {
        val text = """{"info": {"title": "😀 x", "version": "1"}}"""
        val document = json(text)
        assertThat(document.syntaxProblems).isEmpty()
        val version = document.at("/info/version") as ScalarNode
        assertThat(text.substring(version.start, version.end)).isEqualTo("\"1\"")
        assertThat(version.path).isEqualTo(DocumentPath.ofJsonPointer("#/info/version"))
        assertThat(document.position(version.start).character).isEqualTo(text.indexOf("\"1\""))
    }

    @Test
    fun `JSON parser keeps a tree for incomplete input`() {
        val text = """{"info": {"title": "T", "ver"""
        val document = json(text)
        assertThat(document.syntaxProblems).isNotEmpty
        assertThat(document.at("/info/title")).isInstanceOf(ScalarNode::class.java)
        assertThat((document.at("/info") as ObjectNode).properties.map { it.name }).contains("title", "ver")
    }

    @Test
    fun `JSON parser reports a missing comma where it is missing`() {
        val text = "{\n  \"a\": 1\n  \"b\": 2\n}"
        val problems = json(text).syntaxProblems
        assertThat(problems).hasSize(1)
        assertThat(json(text).position(problems.single().start).line).isIn(1, 2)
    }

    @Test
    fun `YAML nodes carry ranges, keys and pointers`() {
        val text = "asyncapi: 3.0.0\nchannels:\n  a/b:\n    address: x\n"
        val document = yaml(text)
        assertThat(document.syntaxProblems).isEmpty()
        val address = document.at("/channels/a~1b/address") as ScalarNode
        assertThat(text.substring(address.start, address.end)).isEqualTo("x")
        val key = (address.parent as PropertyNode).key
        assertThat(text.substring(key.start, key.end)).isEqualTo("address")
        assertThat(key.isKey).isTrue()
    }

    @Test
    fun `YAML parser recovers from a broken line and keeps the rest`() {
        val text = "asyncapi: 3.0.0\ninfo:\n  title: [unclosed\n  version: 1.0.0\nchannels: {}\n"
        val document = yaml(text)
        assertThat(document.syntaxProblems).isNotEmpty
        assertThat(document.at("/asyncapi")).isNotNull
        assertThat(document.at("/channels")).isNotNull
    }

    @Test
    fun `YAML aliases resolve to their anchors`() {
        val document = yaml("a: &x {k: 1}\nb: *x\n")
        assertThat(document.at("/b")?.resolveAlias()).isSameAs(document.at("/a"))
    }

    @Test
    fun `format compatibility follows the plugin's rules`() {
        assertThat(RefKinds.canBeInlined(DocumentFormat.JSON, DocumentFormat.JSON)).isTrue()
        assertThat(RefKinds.canBeInlined(DocumentFormat.YAML, DocumentFormat.YAML)).isTrue()
        assertThat(RefKinds.canBeInlined(DocumentFormat.JSON, DocumentFormat.YAML)).isTrue()
        assertThat(RefKinds.canBeInlined(DocumentFormat.YAML, DocumentFormat.JSON)).isFalse()
    }

    @Test
    fun `expected and actual kinds come from where a reference sits and lands`() {
        val v3 = yaml("asyncapi: 3.0.0\n").spec
        assertThat(RefKinds.expectedAt(DocumentPath.ofJsonPointer("#/channels/c/servers/0"), v3)).isEqualTo(ObjectKind.SERVER)
        assertThat(RefKinds.expectedAt(DocumentPath.ofJsonPointer("#/operations/o/channel"), v3)).isEqualTo(ObjectKind.CHANNEL)
        assertThat(RefKinds.expectedAt(DocumentPath.ofJsonPointer("#/operations/o/reply"), v3)).isEqualTo(ObjectKind.OPERATION_REPLY)
        assertThat(RefKinds.kindsAt(DocumentPath.ofJsonPointer("#/components/servers/s"), v3)).contains(ObjectKind.SERVER)
        val component = yaml("x-asyncapi-channel: 3.0.0\naddress: a\n").spec
        assertThat(RefKinds.kindsAt(DocumentPath.ROOT, component)).contains(ObjectKind.CHANNEL)
    }
}

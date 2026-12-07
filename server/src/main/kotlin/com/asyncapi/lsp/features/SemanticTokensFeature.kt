package com.asyncapi.lsp.features

import com.asyncapi.lsp.spec.SchemaStore
import com.asyncapi.lsp.spec.traverseWithSchemas
import com.asyncapi.lsp.syntax.ScalarNode
import com.asyncapi.lsp.workspace.ParsedDocument
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.SemanticTokens
import org.eclipse.lsp4j.SemanticTokensDelta
import org.eclipse.lsp4j.SemanticTokensEdit
import org.eclipse.lsp4j.SemanticTokensLegend
import org.eclipse.lsp4j.jsonrpc.messages.Either
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Semantic tokens tell apart what plain JSON/YAML grammars cannot:
 * keys the specification defines, `x-` extensions, names the author chose (server, channel,
 * message names…), `$ref` and its target, `{parameters}` in templates, markdown descriptions
 * (an embedded language) and deprecated keys.
 */
class SemanticTokensFeature {

    private data class Token(val start: Int, val end: Int, val type: Int, val modifiers: Int)

    private val previous = ConcurrentHashMap<String, Pair<String, IntArray>>()
    private val ids = AtomicLong()

    fun full(document: ParsedDocument): SemanticTokens {
        val data = encode(document, tokens(document))
        val id = ids.incrementAndGet().toString()
        previous[document.key] = id to data
        return SemanticTokens(id, data.toList())
    }

    fun delta(document: ParsedDocument, previousResultId: String): Either<SemanticTokens, SemanticTokensDelta> {
        val old = previous[document.key]
        val data = encode(document, tokens(document))
        val id = ids.incrementAndGet().toString()
        previous[document.key] = id to data
        if (old == null || old.first != previousResultId) return Either.forLeft(SemanticTokens(id, data.toList()))
        val before = old.second
        var prefix = 0
        while (prefix < before.size && prefix < data.size && before[prefix] == data[prefix]) prefix++
        var suffix = 0
        while (suffix < before.size - prefix && suffix < data.size - prefix &&
            before[before.size - 1 - suffix] == data[data.size - 1 - suffix]
        ) suffix++
        val edits = if (prefix == before.size && prefix == data.size) emptyList()
        else listOf(SemanticTokensEdit(prefix, before.size - prefix - suffix, data.copyOfRange(prefix, data.size - suffix).toList()))
        return Either.forRight(SemanticTokensDelta(edits, id))
    }

    fun range(document: ParsedDocument, range: Range): SemanticTokens {
        val start = document.offset(range.start)
        val end = document.offset(range.end)
        val data = encode(document, tokens(document).filter { it.end >= start && it.start <= end })
        return SemanticTokens(null, data.toList())
    }

    fun forget(key: String) {
        previous.remove(key)
    }

    private fun tokens(document: ParsedDocument): List<Token> {
        val root = document.root ?: return emptyList()
        val json = document.json ?: return emptyList()
        val schema = document.spec.schemaUriOrNull?.let { SchemaStore.root(it) }
        val result = mutableListOf<Token>()

        if (schema == null) {
            // Not an AsyncAPI file: only $ref is interesting.
            root.walk { node ->
                if (node is com.asyncapi.lsp.syntax.PropertyNode && node.name == "\$ref") refTokens(node, result)
            }
            return result.sortedBy { it.start }
        }

        traverseWithSchemas(root, json, schema) { property, parentSchemas, schemas ->
            val key = property.key
            val name = property.name
            val deprecated = schemas.any { it.node.get("deprecated")?.asBoolean() == true }
            val deprecatedBit = if (deprecated) 1 shl MOD_DEPRECATED else 0
            when {
                name == "\$ref" -> refTokens(property, result)
                name.startsWith("x-") -> result += Token(key.start, key.end, TYPE_DECORATOR, deprecatedBit)
                parentSchemas.any { it.node.get("properties")?.has(name) == true } ->
                    result += Token(key.start, key.end, TYPE_PROPERTY, deprecatedBit)
                else -> result += Token(key.start, key.end, TYPE_CLASS, (1 shl MOD_DECLARATION) or deprecatedBit)
            }
            val value = property.value as? ScalarNode
            if (value != null && value.value is String) {
                when (name) {
                    "description" -> result += Token(value.start, value.end, TYPE_STRING, 1 shl MOD_DOCUMENTATION)
                    "address", "host", "pathname", "url" -> templateTokens(value, result)
                }
            }
        }
        return result.sortedBy { it.start }
    }

    private fun refTokens(property: com.asyncapi.lsp.syntax.PropertyNode, result: MutableList<Token>) {
        result += Token(property.key.start, property.key.end, TYPE_KEYWORD, 0)
        val value = property.value as? ScalarNode ?: return
        if (value.value is String) result += Token(value.start, value.end, TYPE_TYPE, 0)
    }

    private fun templateTokens(value: ScalarNode, result: MutableList<Token>) {
        val text = value.stringValue ?: return
        if (value.raw.length - (if (value.quoted) 2 else 0) != text.length) return
        Regex("\\{[^{}]+}").findAll(text).forEach {
            val start = value.contentStart + it.range.first
            result += Token(start, start + it.value.length, TYPE_PARAMETER, 0)
        }
    }

    /** LSP relative encoding. Tokens that span lines are cut to their first line. */
    private fun encode(document: ParsedDocument, tokens: List<Token>): IntArray {
        val data = ArrayList<Int>(tokens.size * 5)
        var lastLine = 0
        var lastChar = 0
        for (token in tokens) {
            val start = document.position(token.start)
            val lineEnd = document.lines.lineEnd(start.line)
            val end = minOf(token.end, lineEnd)
            val length = end - token.start
            if (length <= 0) continue
            val deltaLine = start.line - lastLine
            val deltaChar = if (deltaLine == 0) start.character - lastChar else start.character
            if (deltaLine < 0 || (deltaLine == 0 && deltaChar < 0)) continue
            data += deltaLine
            data += deltaChar
            data += length
            data += token.type
            data += token.modifiers
            lastLine = start.line
            lastChar = start.character
        }
        return data.toIntArray()
    }

    companion object {
        private const val TYPE_PROPERTY = 0
        private const val TYPE_DECORATOR = 1
        private const val TYPE_CLASS = 2
        private const val TYPE_KEYWORD = 3
        private const val TYPE_TYPE = 4
        private const val TYPE_PARAMETER = 5
        private const val TYPE_STRING = 6

        private const val MOD_DECLARATION = 0
        private const val MOD_DEPRECATED = 1
        private const val MOD_DOCUMENTATION = 2

        val LEGEND = SemanticTokensLegend(
            listOf("property", "decorator", "class", "keyword", "type", "parameter", "string"),
            listOf("declaration", "deprecated", "documentation"),
        )
    }
}

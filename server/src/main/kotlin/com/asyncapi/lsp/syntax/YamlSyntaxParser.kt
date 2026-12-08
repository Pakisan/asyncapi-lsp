package com.asyncapi.lsp.syntax

import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.api.lowlevel.Compose
import org.snakeyaml.engine.v2.common.FlowStyle
import org.snakeyaml.engine.v2.common.ScalarStyle
import org.snakeyaml.engine.v2.exceptions.Mark
import org.snakeyaml.engine.v2.exceptions.MarkedYamlEngineException
import org.snakeyaml.engine.v2.nodes.MappingNode
import org.snakeyaml.engine.v2.nodes.Node
import org.snakeyaml.engine.v2.nodes.SequenceNode
import org.snakeyaml.engine.v2.nodes.Tag
import java.math.BigInteger
import java.util.IdentityHashMap
import org.snakeyaml.engine.v2.nodes.ScalarNode as YamlScalar

/**
 * YAML parser built on snakeyaml-engine's composer, which keeps start/end marks for every node.
 *
 * snakeyaml stops at the first error. To still give features a tree while the user is typing, the
 * line holding the error is blanked out (replaced by spaces, so every offset stays valid) and the
 * text is composed again, a bounded number of times. Every error met on the way is reported.
 */
class YamlSyntaxParser(private val text: String) {

    private val problems = mutableListOf<SyntaxProblem>()
    private val index = LineIndex(text)

    /** Maps snakeyaml code-point indices to UTF-16 offsets; identity when the text has no surrogates. */
    private val codePointToOffset: IntArray? =
        if (text.none { it.isSurrogate() }) null
        else IntArray(text.codePointCount(0, text.length) + 1).also { table ->
            var offset = 0
            var cp = 0
            while (offset < text.length) {
                table[cp++] = offset
                offset += Character.charCount(text.codePointAt(offset))
            }
            table[cp] = text.length
        }

    fun parse(): Pair<SyntaxNode?, List<SyntaxProblem>> {
        var working = text
        repeat(MAX_RECOVERY_ATTEMPTS) {
            try {
                val documents = Compose(SETTINGS).composeAllFromString(working).iterator()
                val first = if (documents.hasNext()) documents.next() else null
                val converted = first?.let { Converter().convert(it) }
                // Pull the remaining documents so that errors in them are reported too.
                while (documents.hasNext()) documents.next()
                return converted to problems
            } catch (e: MarkedYamlEngineException) {
                val mark = e.problemMark.orElse(null) ?: e.contextMark.orElse(null)
                val offset = mark?.let { offsetOf(it) } ?: working.length
                val message = listOfNotNull(e.context, e.problem).joinToString(": ").ifBlank { "Invalid YAML" }
                val line = index.lineOf(offset)
                problems += SyntaxProblem(offset, (offset + 1).coerceAtMost(index.lineEnd(line).coerceAtLeast(offset)), message.replaceFirstChar { it.uppercase() })
                // An unclosed flow collection is reported far from where it opened: blank from its
                // opening bracket first, keeping the key before it.
                val context = e.contextMark.orElse(null)?.let { offsetOf(it) }?.takeIf { index.lineOf(it) != line }
                val next = context?.let { blankFrom(working, it) }?.takeIf { it != working }
                    ?: blankLine(working, line).takeIf { it != working }
                    ?: blankLine(working, (line - 1).coerceAtLeast(0))
                if (next == working) return null to problems
                working = next
            } catch (e: Exception) {
                problems += SyntaxProblem(0, 0, e.message ?: "Invalid YAML")
                return null to problems
            }
        }
        return null to problems
    }

    private fun blankFrom(source: String, offset: Int): String {
        val end = index.lineEnd(index.lineOf(offset))
        if (offset >= end || source.substring(offset, end).isBlank()) return source
        return source.substring(0, offset) + " ".repeat(end - offset) + source.substring(end)
    }

    private fun blankLine(source: String, line: Int): String {
        val start = index.lineStart(line)
        val end = index.lineEnd(line)
        if (start >= end || source.substring(start, end).isBlank()) return source
        return source.substring(0, start) + " ".repeat(end - start) + source.substring(end)
    }

    private fun offsetOf(mark: Mark): Int {
        val table = codePointToOffset ?: return mark.index.coerceIn(0, text.length)
        return table[mark.index.coerceIn(0, table.size - 1)]
    }

    private fun startOf(node: Node): Int = node.startMark.map { offsetOf(it) }.orElse(0)
    private fun endOf(node: Node): Int = node.endMark.map { offsetOf(it) }.orElse(startOf(node))

    private inner class Converter {
        private val seen = IdentityHashMap<Node, SyntaxNode>()

        fun convert(node: Node, aliasAt: Int = -1): SyntaxNode {
            seen[node]?.let { known ->
                val at = if (aliasAt >= 0) aliasAt else known.start
                return AliasNode(at, at, node.anchor.map { it.value }.orElse("")).also { it.target = known }
            }
            return when (node) {
                is MappingNode -> {
                    val result = ObjectNode(startOf(node), endOf(node))
                    result.flow = node.flowStyle == FlowStyle.FLOW
                    seen[node] = result
                    for (tuple in node.value) {
                        val keyNode = tuple.keyNode
                        val key = convert(keyNode) as? ScalarNode
                            ?: ScalarNode(startOf(keyNode), endOf(keyNode), "", ScalarKind.STRING, "", false)
                        val property = PropertyNode(key.start, key.end, key)
                        val colon = text.indexOf(':', key.end).takeIf { it >= 0 && it <= startOf(tuple.valueNode).coerceAtLeast(key.end) }
                        property.colonOffset = colon ?: -1
                        val value = convert(tuple.valueNode, aliasAt = startOf(tuple.valueNode))
                        // `key:` with nothing after it: snakeyaml reports an empty null scalar.
                        property.value = value
                        property.end = maxOf(value.end, key.end, (colon ?: -1) + 1)
                        result.add(property)
                    }
                    trimTrailingWhitespace(result)
                    result
                }
                is SequenceNode -> {
                    val result = ArrayNode(startOf(node), endOf(node))
                    result.flow = node.flowStyle == FlowStyle.FLOW
                    seen[node] = result
                    node.value.forEach { result.add(convert(it, aliasAt = startOf(it))) }
                    trimTrailingWhitespace(result)
                    result
                }
                is YamlScalar -> {
                    val start = startOf(node)
                    val end = endOf(node)
                    val raw = text.substring(start.coerceAtMost(text.length), end.coerceIn(start, text.length))
                    val quoted = node.scalarStyle == ScalarStyle.SINGLE_QUOTED || node.scalarStyle == ScalarStyle.DOUBLE_QUOTED
                    val (value, kind) = typed(node)
                    ScalarNode(start, end, value, kind, raw, quoted).also { seen[node] = it }
                }
                else -> ScalarNode(startOf(node), endOf(node), null, ScalarKind.NULL, "", false)
            }
        }

        /** Block collections end where the next token starts; pull the end back to the last content. */
        private fun trimTrailingWhitespace(node: SyntaxNode) {
            val last = node.children.lastOrNull() ?: return
            if (node.end > last.end) {
                var end = node.end
                while (end > last.end && text[end - 1].isWhitespace()) end--
                if (node is ObjectNode && !node.flow || node is ArrayNode && !node.flow) node.end = end
            }
        }

        private fun typed(node: YamlScalar): Pair<Any?, ScalarKind> {
            val raw = node.value
            if (node.scalarStyle != ScalarStyle.PLAIN) return raw to ScalarKind.STRING
            return when (node.tag) {
                Tag.NULL -> null to ScalarKind.NULL
                Tag.BOOL -> raw.lowercase().let { it == "true" || it == "yes" || it == "on" } to ScalarKind.BOOLEAN
                Tag.INT -> (raw.replace("_", "").let { s ->
                    runCatching {
                        when {
                            s.startsWith("0x") -> BigInteger(s.substring(2), 16)
                            s.startsWith("0o") -> BigInteger(s.substring(2), 8)
                            else -> BigInteger(s)
                        }.let { if (it.bitLength() < 63) it.toLong() else it }
                    }.getOrNull()
                } ?: raw) to ScalarKind.NUMBER
                Tag.FLOAT -> (raw.toDoubleOrNull() ?: raw) to ScalarKind.NUMBER
                else -> raw to ScalarKind.STRING
            }
        }
    }

    private companion object {
        const val MAX_RECOVERY_ATTEMPTS = 25
        val SETTINGS: LoadSettings = LoadSettings.builder()
            .setUseMarks(true)
            .setAllowDuplicateKeys(true)
            .setAllowRecursiveKeys(false)
            .setMaxAliasesForCollections(200)
            .setCodePointLimit(64 * 1024 * 1024)
            .build()
    }
}

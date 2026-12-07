package com.asyncapi.lsp.features

import com.asyncapi.lsp.documentpath.DocumentPath
import com.asyncapi.lsp.reference.format.DocumentFormat
import com.asyncapi.lsp.syntax.ArrayNode
import com.asyncapi.lsp.syntax.ObjectNode
import com.asyncapi.lsp.syntax.PropertyNode
import com.asyncapi.lsp.syntax.ScalarNode
import com.asyncapi.lsp.syntax.SyntaxNode
import com.asyncapi.lsp.workspace.ParsedDocument

/**
 * What is being completed at a caret.
 *
 * @property path for [Kind.KEY], the object receiving the key; for [Kind.VALUE], the value itself.
 * @property document the snapshot to answer from; for YAML it is a patched copy that parses.
 * @property replaceStart / replaceEnd the text the completion replaces, in the *original* document.
 * @property typed what the user typed so far (unquoted).
 */
data class CompletionContext(
    val kind: Kind,
    val path: DocumentPath,
    val document: ParsedDocument,
    val replaceStart: Int,
    val replaceEnd: Int,
    val typed: String,
    val existingKeys: Set<String> = emptySet(),
    /** JSON: the token being replaced is already inside quotes. */
    val quoted: Boolean = false,
    /** JSON: a colon already follows the key, so only the name must be inserted. */
    val hasColon: Boolean = false,
    /** JSON: a comma must precede / follow the inserted property. */
    val commaBefore: Boolean = false,
    val commaAfter: Boolean = false,
    /** YAML: indentation of the key line, for multi-line insertions. */
    val indent: String = "",
    /** The node of the value being completed, when there is one. */
    val valueNode: SyntaxNode? = null,
) {
    enum class Kind { KEY, VALUE }

    companion object {
        const val PLACEHOLDER = "__asyncapi_completion__"

        fun at(document: ParsedDocument, offset: Int): List<CompletionContext> =
            if (document.format == DocumentFormat.JSON) json(document, offset) else yaml(document, offset)

        // ---- JSON --------------------------------------------------------------------------------

        private fun json(document: ParsedDocument, offset: Int): List<CompletionContext> {
            val root = document.root ?: return listOf(CompletionContext(Kind.KEY, DocumentPath.ROOT, document, offset, offset, ""))
            val node = root.nodeAt(offset) ?: return emptyList()
            return when (node) {
                is ScalarNode -> {
                    val parent = node.parent
                    if (node.isKey) {
                        val property = parent as PropertyNode
                        val obj = property.parent as? ObjectNode
                        val typed = Texts.slice(document, node.contentStart, offset)
                        listOf(
                            CompletionContext(
                                Kind.KEY, obj?.path ?: DocumentPath.ROOT, document, node.start, node.end, typed,
                                existingKeys = obj?.properties?.filter { it !== property }?.map { it.name }?.toSet().orEmpty(),
                                quoted = node.quoted, hasColon = property.colonOffset >= 0,
                                commaAfter = needsCommaAfter(document, node.end) && property.colonOffset < 0,
                            ),
                        )
                    } else {
                        val typed = Texts.slice(document, node.contentStart, offset)
                        listOf(CompletionContext(Kind.VALUE, node.path, document, node.start, node.end, typed, quoted = node.quoted, valueNode = node))
                    }
                }
                is PropertyNode -> {
                    if (node.colonOffset in 0 until offset) {
                        listOf(CompletionContext(Kind.VALUE, node.path, document, offset, offset, ""))
                    } else {
                        emptyList()
                    }
                }
                is ObjectNode -> listOf(
                    CompletionContext(
                        Kind.KEY, node.path, document, offset, offset, "",
                        existingKeys = node.properties.map { it.name }.toSet(),
                        commaBefore = needsCommaBefore(document, offset),
                        commaAfter = needsCommaAfter(document, offset),
                    ),
                )
                is ArrayNode -> {
                    val index = node.items.count { it.end <= offset }
                    listOf(
                        CompletionContext(
                            Kind.VALUE, node.path.element(index), document, offset, offset, "",
                            commaBefore = needsCommaBefore(document, offset), commaAfter = needsCommaAfter(document, offset),
                        ),
                    )
                }
                else -> emptyList()
            }
        }

        private fun needsCommaBefore(document: ParsedDocument, offset: Int): Boolean {
            var i = offset - 1
            while (i >= 0 && document.text[i].isWhitespace()) i--
            return i >= 0 && document.text[i] !in "{[,"
        }

        private fun needsCommaAfter(document: ParsedDocument, offset: Int): Boolean {
            var i = offset
            while (i < document.text.length && document.text[i].isWhitespace()) i++
            return i < document.text.length && document.text[i] == '"'
        }

        // ---- YAML --------------------------------------------------------------------------------

        private val KEY_LINE = Regex("^(\\s*)((?:- +)*)([^:#]*)$")
        private val VALUE_LINE = Regex("^(\\s*)((?:- +)*)((?:\"[^\"]*\"|'[^']*'|[^:#'\"]+)):(\\s*)(.*)$")

        /**
         * snakeyaml cannot parse half-typed lines, so the caret line is replaced by one that parses
         * and carries a placeholder; the placeholder's position in the tree says what is completed.
         */
        private fun yaml(document: ParsedDocument, offset: Int): List<CompletionContext> {
            val lines = document.lines
            val lineNumber = lines.lineOf(offset)
            val lineStart = lines.lineStart(lineNumber)
            val lineEnd = lines.lineEnd(lineNumber)
            val prefix = document.text.substring(lineStart, offset)
            val suffix = document.text.substring(offset, lineEnd)

            VALUE_LINE.matchEntire(prefix)?.let { match ->
                val indent = match.groupValues[1]
                val dashes = match.groupValues[2]
                val key = match.groupValues[3]
                val typedRaw = match.groupValues[5]
                val valueStart = lineStart + match.groups[5]!!.range.first
                // Inside a flow collection the line is not a simple `key: value`.
                if (typedRaw.startsWith("[") || typedRaw.startsWith("{")) return emptyList()
                val patched = patch(document, lineStart, lineEnd, "$indent$dashes$key: $PLACEHOLDER")
                val placeholder = findScalar(patched.root, PLACEHOLDER) ?: return emptyList()
                val typed = typedRaw.trim().trim('"', '\'')
                val valueEnd = lineStart + prefix.length + suffix.trimEnd().length
                return listOf(
                    CompletionContext(
                        Kind.VALUE, placeholder.path, patched, valueStart.coerceAtMost(offset), valueEnd.coerceAtLeast(offset), typed,
                        quoted = typedRaw.startsWith("\"") || typedRaw.startsWith("'"), indent = indent,
                        valueNode = document.root?.nodeAt(offset)?.takeIf { it is ScalarNode && !it.isKey },
                    ),
                )
            }

            KEY_LINE.matchEntire(prefix)?.let { match ->
                val indent = match.groupValues[1]
                val dashes = match.groupValues[2]
                val typed = match.groupValues[3]
                val replaceStart = lineStart + indent.length + dashes.length
                val replaceEnd = lineStart + prefix.length + suffix.substringBefore(':').trimEnd().length
                val contexts = mutableListOf<CompletionContext>()

                val asKey = patch(document, lineStart, lineEnd, "$indent$dashes$PLACEHOLDER: ")
                findKey(asKey.root, PLACEHOLDER)?.let { property ->
                    val obj = property.parent as? ObjectNode
                    contexts += CompletionContext(
                        Kind.KEY, obj?.path ?: DocumentPath.ROOT, asKey, replaceStart, replaceEnd.coerceAtLeast(offset), typed.trim(),
                        existingKeys = obj?.properties?.filter { it !== property }?.map { it.name }?.toSet().orEmpty(),
                        hasColon = suffix.contains(':'),
                        indent = " ".repeat(document.position(lineStart + indent.length + dashes.length).character),
                    )
                }
                if (dashes.isNotEmpty()) {
                    val asItem = patch(document, lineStart, lineEnd, "$indent$dashes$PLACEHOLDER")
                    findScalar(asItem.root, PLACEHOLDER)?.let { scalar ->
                        contexts += CompletionContext(Kind.VALUE, scalar.path, asItem, replaceStart, replaceEnd.coerceAtLeast(offset), typed.trim(), indent = indent)
                    }
                }
                return contexts
            }
            return emptyList()
        }

        private fun patch(document: ParsedDocument, start: Int, end: Int, replacement: String): ParsedDocument {
            val text = document.text.substring(0, start) + replacement + document.text.substring(end)
            return ParsedDocument(document.uri, document.version, text)
        }

        private fun findKey(root: SyntaxNode?, name: String): PropertyNode? {
            var found: PropertyNode? = null
            root?.walk { if (found == null && it is PropertyNode && it.name == name) found = it }
            return found
        }

        private fun findScalar(root: SyntaxNode?, value: String): ScalarNode? {
            var found: ScalarNode? = null
            root?.walk { if (found == null && it is ScalarNode && !it.isKey && it.value == value) found = it }
            return found
        }
    }
}

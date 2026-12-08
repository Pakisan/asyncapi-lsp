package com.asyncapi.lsp.features

import com.asyncapi.lsp.ServerContext
import com.asyncapi.lsp.reference.format.DocumentFormat
import com.asyncapi.lsp.syntax.AliasNode
import com.asyncapi.lsp.syntax.ArrayNode
import com.asyncapi.lsp.syntax.ObjectNode
import com.asyncapi.lsp.syntax.PropertyNode
import com.asyncapi.lsp.syntax.ScalarNode
import com.asyncapi.lsp.syntax.SyntaxNode
import com.asyncapi.lsp.workspace.ParsedDocument
import org.eclipse.lsp4j.FormattingOptions
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextEdit

/**
 * Formatting that never round-trips through a JSON/YAML library, so nothing the author wrote is
 * lost: JSON is re-printed from the tree using each scalar's original text; YAML keeps every line
 * (comments, block scalars, quoting) and only fixes indentation.
 */
class Formatting(private val context: ServerContext) {

    fun format(document: ParsedDocument, options: FormattingOptions, sortKeys: Boolean = context.settings.formatSortKeys): List<TextEdit> {
        if (document.syntaxProblems.isNotEmpty()) return emptyList()
        val root = document.root ?: return emptyList()
        val unit = unit(options)
        var text = if (document.format == DocumentFormat.JSON) {
            printJson(document, root, 0, unit, sortKeys)
        } else {
            reindentYaml(document, unit, 0 until document.lines.lineCount)
        }
        text = finalNewline(text, options, document.text)
        if (text == document.text) return emptyList()
        return listOf(TextEdit(document.range(0, document.text.length), text))
    }

    fun formatRange(document: ParsedDocument, range: Range, options: FormattingOptions): List<TextEdit> {
        if (document.syntaxProblems.isNotEmpty()) return emptyList()
        val root = document.root ?: return emptyList()
        val unit = unit(options)
        val start = document.offset(range.start)
        val end = document.offset(range.end)
        if (document.format == DocumentFormat.YAML) {
            val firstLine = document.lines.lineOf(start)
            val lastLine = document.lines.lineOf(end)
            val formatted = reindentYaml(document, unit, firstLine..lastLine)
            if (formatted == document.text) return emptyList()
            return listOf(TextEdit(document.range(0, document.text.length), formatted))
        }
        var node: SyntaxNode? = root.nodeAt(start)
        while (node != null && !(node.start <= start && node.end >= end && (node is ObjectNode || node is ArrayNode))) node = node.parent
        node ?: return emptyList()
        val indent = Texts.indentAt(document, node.start)
        val level = if (unit == "\t") indent.count { it == '\t' } else indent.length / unit.length.coerceAtLeast(1)
        val printed = printJson(document, node, level, unit, context.settings.formatSortKeys)
        if (printed == Texts.slice(document, node.start, node.end)) return emptyList()
        return listOf(TextEdit(document.range(node), printed))
    }

    /** After `}` or `]`, format the container just closed. */
    fun onType(document: ParsedDocument, offset: Int, ch: String, options: FormattingOptions): List<TextEdit> {
        if (document.format != DocumentFormat.JSON || (ch != "}" && ch != "]")) return emptyList()
        val node = document.root?.nodeAt((offset - 1).coerceAtLeast(0)) ?: return emptyList()
        val container = Edits.smallestContainer(node) ?: return emptyList()
        return formatRange(document, document.range(container), options)
    }

    private fun unit(options: FormattingOptions) = if (options.isInsertSpaces) " ".repeat(options.tabSize.coerceIn(1, 8)) else "\t"

    private fun finalNewline(text: String, options: FormattingOptions, original: String): String {
        var result = text
        if (options.isTrimFinalNewlines) result = result.trimEnd('\n', '\r')
        val wantsNewline = options.isInsertFinalNewline || original.endsWith("\n")
        if (wantsNewline && !result.endsWith("\n")) result += "\n"
        return result
    }

    // ---- JSON ----------------------------------------------------------------------------------

    private fun printJson(document: ParsedDocument, node: SyntaxNode, level: Int, unit: String, sortKeys: Boolean): String {
        val indent = unit.repeat(level)
        val inner = unit.repeat(level + 1)
        return when (node) {
            is ObjectNode -> {
                if (node.properties.isEmpty()) "{}"
                else {
                    val properties = if (sortKeys) sorted(document, node) else node.properties
                    properties.joinToString(",\n", "{\n", "\n$indent}") { property ->
                        val key = Texts.jsonString(property.name)
                        val value = property.value?.let { printJson(document, it, level + 1, unit, sortKeys) } ?: "null"
                        "$inner$key: $value"
                    }
                }
            }
            is ArrayNode -> {
                if (node.items.isEmpty()) "[]"
                else if (node.items.all { it is ScalarNode } && node.items.sumOf { it.end - it.start } < 60) {
                    node.items.joinToString(", ", "[", "]") { printJson(document, it, level + 1, unit, sortKeys) }
                } else {
                    node.items.joinToString(",\n", "[\n", "\n$indent]") { inner + printJson(document, it, level + 1, unit, sortKeys) }
                }
            }
            is ScalarNode -> node.raw
            is PropertyNode -> node.value?.let { printJson(document, it, level, unit, sortKeys) } ?: "null"
            is AliasNode -> "null"
        }
    }

    /** Specification order: properties in the order the JSON Schema declares them, extensions last. */
    private fun sorted(document: ParsedDocument, obj: ObjectNode): List<PropertyNode> {
        val order = document.schemaFactsAt(obj.path).properties.keys.toList()
        if (order.isEmpty()) return obj.properties
        return obj.properties.sortedWith(compareBy({
            val i = order.indexOf(it.name)
            when {
                i >= 0 -> i
                it.name.startsWith("x-") -> Int.MAX_VALUE
                else -> Int.MAX_VALUE - 1
            }
        }))
    }

    // ---- YAML ----------------------------------------------------------------------------------

    /**
     * Each line that starts a block mapping key or a block sequence item gets the indentation its
     * depth calls for; every other line (comments, continuation of scalars, flow collections)
     * moves by the same amount as the line before it, so relative layout is preserved.
     */
    private fun reindentYaml(document: ParsedDocument, unit: String, lines: IntRange): String {
        val root = document.root ?: return document.text
        val width = if (unit == "\t") 2 else unit.length
        val desired = HashMap<Int, Int>()

        fun anchor(offset: Int, column: Int) {
            val line = document.lines.lineOf(offset)
            val lineText = document.lines.lineText(line)
            val firstToken = lineText.length - lineText.trimStart().length
            if (document.position(offset).character == firstToken) desired.putIfAbsent(line, column)
        }

        fun visit(node: SyntaxNode, base: Int) {
            when (node) {
                is ObjectNode -> if (!node.flow) node.properties.forEach { property ->
                    anchor(property.key.start, base)
                    property.value?.let { visit(it, base + width) }
                }
                is ArrayNode -> if (!node.flow) node.items.forEach { item ->
                    val dash = document.text.lastIndexOf('-', item.start.coerceAtLeast(1) - 1).takeIf { it >= 0 } ?: item.start
                    anchor(dash, base)
                    val itemColumn = base + (item.start - dash).coerceAtLeast(2)
                    when (item) {
                        is ObjectNode -> if (!item.flow) item.properties.forEachIndexed { i, property ->
                            if (i > 0) anchor(property.key.start, itemColumn)
                            property.value?.let { visit(it, itemColumn + width) }
                        }
                        is ArrayNode -> visit(item, itemColumn)
                        else -> Unit
                    }
                }
                else -> Unit
            }
        }
        visit(root, 0)

        val out = StringBuilder()
        var delta = 0
        for (line in 0 until document.lines.lineCount) {
            val start = document.lines.lineStart(line)
            val end = document.lines.lineEnd(line)
            val text = document.text.substring(start, end)
            val separatorEnd = if (line + 1 < document.lines.lineCount) document.lines.lineStart(line + 1) else document.text.length
            val separator = document.text.substring(end, separatorEnd)
            val current = text.length - text.trimStart().length
            val inRange = line in lines
            if (text.isBlank()) {
                out.append(if (inRange) "" else text).append(separator)
                continue
            }
            desired[line]?.let { delta = it - current }
            val newIndent = (current + delta).coerceAtLeast(0)
            out.append(if (inRange) " ".repeat(newIndent) + text.trimStart() else text).append(separator)
        }
        return out.toString()
    }
}

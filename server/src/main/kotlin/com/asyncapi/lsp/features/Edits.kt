package com.asyncapi.lsp.features

import com.asyncapi.lsp.reference.format.DocumentFormat
import com.asyncapi.lsp.syntax.ArrayNode
import com.asyncapi.lsp.syntax.ObjectNode
import com.asyncapi.lsp.syntax.PropertyNode
import com.asyncapi.lsp.syntax.ScalarNode
import com.asyncapi.lsp.syntax.SyntaxNode
import com.asyncapi.lsp.workspace.ParsedDocument
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import org.eclipse.lsp4j.TextEdit

/** Text edits that keep the document's own layout: insert, remove and replace properties. */
object Edits {

    fun indentUnit(document: ParsedDocument): String {
        for (line in 0 until minOf(document.lines.lineCount, 200)) {
            val text = document.lines.lineText(line)
            val indent = text.takeWhile { it == ' ' || it == '\t' }
            if (indent.isNotEmpty() && text.length > indent.length) return if (indent.startsWith("\t")) "\t" else " ".repeat(minOf(indent.length, 4))
        }
        return "  "
    }

    fun lineIndent(document: ParsedDocument, offset: Int): String = Texts.indentAt(document, offset)

    fun columnIndent(document: ParsedDocument, offset: Int): String = " ".repeat(document.position(offset).character)

    /** [value] rendered for insertion after `name:` (YAML) or `"name": ` (JSON) at [baseIndent]. */
    fun renderValue(value: JsonNode, format: DocumentFormat, baseIndent: String, unit: String): String {
        if (format == DocumentFormat.JSON) {
            return Texts.write(value, DocumentFormat.JSON, unit.length.coerceAtLeast(1)).lines()
                .mapIndexed { i, line -> if (i == 0) line else baseIndent + line }.joinToString("\n")
        }
        if (value.isValueNode) return " " + Texts.literal(value, DocumentFormat.YAML)
        if (value.isEmpty) return if (value.isObject) " {}" else " []"
        val body = Texts.write(value, DocumentFormat.YAML).lines().joinToString("\n") { baseIndent + unit + it }
        return "\n" + body
    }

    private fun keyText(name: String, format: DocumentFormat): String =
        if (format == DocumentFormat.JSON) Texts.jsonString(name) else Texts.yamlString(name)

    /** Adds `name: value` as the last property of [obj]. */
    fun insertProperty(document: ParsedDocument, obj: ObjectNode, name: String, value: JsonNode): TextEdit {
        val unit = indentUnit(document)
        val format = document.format
        val key = keyText(name, format)
        if (format == DocumentFormat.JSON) {
            if (obj.properties.isEmpty()) {
                val base = lineIndent(document, obj.start)
                val text = "{\n$base$unit$key: ${renderValue(value, format, base + unit, unit)}\n$base}"
                return TextEdit(document.range(obj), text)
            }
            val last = obj.properties.last()
            val indent = lineIndent(document, obj.properties.first().start)
            return TextEdit(document.range(last.end, last.end), ",\n$indent$key: ${renderValue(value, format, indent, unit)}")
        }
        if (obj.flow || obj.properties.isEmpty()) {
            val owner = obj.parent as? PropertyNode
            val base = if (owner != null) columnIndent(document, owner.start) + unit else ""
            val entries = (obj.properties.map { it.name to it.value?.toJsonNode() } + (name to value))
            val text = entries.joinToString("") { (n, v) -> "\n$base${keyText(n, format)}:${renderValue(v ?: JsonNodeFactory.instance.nullNode(), format, base, unit)}" }
            return if (owner == null && obj.properties.isEmpty() && obj.start == obj.end) {
                TextEdit(document.range(obj.start, obj.start), text.removePrefix("\n"))
            } else {
                TextEdit(document.range(obj), text.let { if (owner == null) it.removePrefix("\n") else it })
            }
        }
        val last = obj.properties.last()
        val indent = columnIndent(document, obj.properties.first().start)
        val insertAt = lineEndAfter(document, last.end)
        return TextEdit(document.range(insertAt, insertAt), "\n$indent$key:${renderValue(value, format, indent, unit)}")
    }

    /**
     * Makes sure [segments] exist below the root, creating missing objects, and puts [value] at the
     * end. Returns `null` when an existing segment is not an object.
     */
    fun insertAtPath(document: ParsedDocument, segments: List<String>, value: JsonNode): TextEdit? {
        val root = document.root as? ObjectNode ?: return null
        var current: ObjectNode = root
        var index = 0
        while (index < segments.size - 1) {
            val next = current.property(segments[index])?.value?.resolveAlias() ?: break
            current = next as? ObjectNode ?: return null
            index++
        }
        if (current.property(segments[index]) != null && index == segments.size - 1) return null
        var nested: JsonNode = value
        for (i in segments.size - 1 downTo index + 1) {
            nested = JsonNodeFactory.instance.objectNode().set<JsonNode>(segments[i], nested)
        }
        return insertProperty(document, current, segments[index], nested)
    }

    /** Removes [property] including its separator (JSON comma, YAML lines). */
    fun removeProperty(document: ParsedDocument, property: PropertyNode): TextEdit {
        val obj = property.parent as ObjectNode
        if (document.format == DocumentFormat.JSON || obj.flow) {
            val index = obj.properties.indexOf(property)
            val (start, end) = when {
                obj.properties.size == 1 -> property.start to property.end
                index < obj.properties.size - 1 -> property.start to obj.properties[index + 1].start
                else -> obj.properties[index - 1].end to property.end
            }
            return TextEdit(document.range(start, end), "")
        }
        val startLine = document.lines.lineOf(property.start)
        val endLine = document.lines.lineOf(property.end.coerceAtLeast(property.start))
        val start = document.lines.lineStart(startLine)
        val end = if (endLine + 1 < document.lines.lineCount) document.lines.lineStart(endLine + 1) else document.text.length
        return TextEdit(document.range(start, end), "")
    }

    /** Replaces the value of [property] with [value], keeping the key. */
    fun replaceValue(document: ParsedDocument, property: PropertyNode, value: JsonNode): TextEdit {
        val unit = indentUnit(document)
        val indent = if (document.format == DocumentFormat.JSON) lineIndent(document, property.start) else columnIndent(document, property.start)
        val colon = property.colonOffset.takeIf { it >= 0 } ?: property.key.end
        val rendered = renderValue(value, document.format, indent, unit)
        val end = property.value?.end ?: property.end
        return if (document.format == DocumentFormat.JSON) {
            TextEdit(document.range(colon + 1, end), " $rendered")
        } else {
            TextEdit(document.range(colon + 1, end), rendered)
        }
    }

    /** Text replacing a key (keeping its quoting style). */
    fun renameKey(document: ParsedDocument, key: ScalarNode, newName: String): TextEdit {
        val text = when {
            document.format == DocumentFormat.JSON -> Texts.jsonString(newName)
            key.quoted && key.raw.startsWith("'") -> "'" + newName.replace("'", "''") + "'"
            key.quoted -> Texts.jsonString(newName)
            else -> Texts.yamlString(newName)
        }
        return TextEdit(document.range(key), text)
    }

    /** Text replacing a string scalar value (keeping the document's quoting conventions). */
    fun replaceString(document: ParsedDocument, scalar: ScalarNode, value: String): TextEdit {
        val text = when {
            document.format == DocumentFormat.JSON -> Texts.jsonString(value)
            scalar.quoted && scalar.raw.startsWith("'") -> "'" + value.replace("'", "''") + "'"
            scalar.quoted -> Texts.jsonString(value)
            else -> Texts.yamlString(value)
        }
        return TextEdit(document.range(scalar), text)
    }

    private fun lineEndAfter(document: ParsedDocument, offset: Int): Int {
        var position = offset
        // Trailing comments on the last line of the value stay on that line.
        val line = document.lines.lineOf((position - 1).coerceAtLeast(0))
        position = maxOf(position, document.lines.lineEnd(line))
        return position
    }

    fun smallestContainer(node: SyntaxNode?): SyntaxNode? {
        var current = node
        while (current != null && current !is ObjectNode && current !is ArrayNode) current = current.parent
        return current
    }
}

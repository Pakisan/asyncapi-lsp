package com.asyncapi.lsp.features

import com.asyncapi.lsp.reference.format.DocumentFormat
import com.asyncapi.lsp.syntax.SyntaxNode
import com.asyncapi.lsp.workspace.ParsedDocument
import com.fasterxml.jackson.core.util.DefaultIndenter
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator
import org.eclipse.lsp4j.MarkupContent
import org.eclipse.lsp4j.MarkupKind

/** Rendering helpers shared by features. */
object Texts {
    private val json = ObjectMapper()
    private val yaml = ObjectMapper(
        YAMLFactory.builder()
            .disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER)
            .enable(YAMLGenerator.Feature.MINIMIZE_QUOTES)
            .enable(YAMLGenerator.Feature.INDENT_ARRAYS_WITH_INDICATOR)
            .build(),
    )

    fun write(node: JsonNode, format: DocumentFormat, indent: Int = 2): String = when (format) {
        DocumentFormat.YAML -> yaml.writeValueAsString(node).trimEnd()
        else -> {
            val printer = DefaultPrettyPrinter()
                .withObjectIndenter(DefaultIndenter(" ".repeat(indent), "\n"))
                .withArrayIndenter(DefaultIndenter(" ".repeat(indent), "\n"))
                .withSeparators(
                    com.fasterxml.jackson.core.util.Separators.createDefaultInstance()
                        .withObjectFieldValueSpacing(com.fasterxml.jackson.core.util.Separators.Spacing.AFTER),
                )
            json.writer(printer).writeValueAsString(node)
        }
    }

    /** A scalar literal as it should be typed into a document of [format]. */
    fun literal(value: JsonNode, format: DocumentFormat): String = when {
        format == DocumentFormat.JSON -> json.writeValueAsString(value)
        value.isTextual -> yamlString(value.asText())
        else -> json.writeValueAsString(value)
    }

    fun yamlString(value: String): String {
        val plain = value.isNotEmpty() &&
            !value.first().isWhitespace() && !value.last().isWhitespace() &&
            value.first() !in "!&*-?{}[],#|>@`\"'%:" &&
            !value.contains(": ") && !value.contains(" #") &&
            value.lowercase() !in setOf("true", "false", "null", "yes", "no", "on", "off", "~") &&
            value.toDoubleOrNull() == null
        return if (plain) value else json.writeValueAsString(value)
    }

    fun jsonString(value: String): String = json.writeValueAsString(value)

    fun markdown(text: String): MarkupContent = MarkupContent(MarkupKind.MARKDOWN, text)

    fun fence(format: DocumentFormat): String = if (format == DocumentFormat.YAML) "yaml" else "json"

    /** Leading whitespace of the line holding [offset]. */
    fun indentAt(document: ParsedDocument, offset: Int): String {
        val line = document.lines.lineText(document.lines.lineOf(offset))
        return line.takeWhile { it == ' ' || it == '\t' }
    }

    /** Column (in characters) where [node] starts. */
    fun column(document: ParsedDocument, node: SyntaxNode): Int = document.position(node.start).character

    /** Text of the document between two offsets, clamped. */
    fun slice(document: ParsedDocument, start: Int, end: Int): String =
        document.text.substring(start.coerceIn(0, document.text.length), end.coerceIn(start.coerceIn(0, document.text.length), document.text.length))

    /** Cuts a preview to at most [maxLines] lines. */
    fun truncate(text: String, maxLines: Int = 40): String {
        val lines = text.lines()
        return if (lines.size <= maxLines) text else lines.take(maxLines).joinToString("\n") + "\n…"
    }
}

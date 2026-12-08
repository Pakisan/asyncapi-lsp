package com.asyncapi.lsp.workspace

import com.asyncapi.lsp.documentpath.DocumentPath
import com.asyncapi.lsp.reference.format.DocumentFormat
import com.asyncapi.lsp.spec.SchemaFacts
import com.asyncapi.lsp.spec.SchemaNavigator
import com.asyncapi.lsp.spec.SchemaStore
import com.asyncapi.lsp.spec.SpecKind
import com.asyncapi.lsp.spec.SpecRecognizer
import com.asyncapi.lsp.syntax.JsonSyntaxParser
import com.asyncapi.lsp.syntax.LineIndex
import com.asyncapi.lsp.syntax.SyntaxNode
import com.asyncapi.lsp.syntax.SyntaxProblem
import com.asyncapi.lsp.syntax.YamlSyntaxParser
import com.fasterxml.jackson.databind.JsonNode
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import java.net.URI

/**
 * An immutable snapshot of one document: its text, its tree, and what kind of AsyncAPI file it is.
 * Everything derived is computed lazily and at most once per snapshot.
 */
class ParsedDocument(
    /** URI as the client spells it; use this when talking back to the client. */
    val uri: String,
    val version: Int,
    val text: String,
    languageId: String? = null,
) {
    val key: String = Uris.key(uri)
    val javaUri: URI = Uris.toUri(uri)
    val format: DocumentFormat = detectFormat(uri, languageId, text)
    val lines: LineIndex by lazy { LineIndex(text) }

    private val parsed: Pair<SyntaxNode?, List<SyntaxProblem>> by lazy {
        if (format == DocumentFormat.JSON) JsonSyntaxParser(text).parse() else YamlSyntaxParser(text).parse()
    }

    val root: SyntaxNode? get() = parsed.first
    val syntaxProblems: List<SyntaxProblem> get() = parsed.second

    /** The tree as plain JSON, for schema validation and the reference engine. */
    val json: JsonNode? by lazy { root?.toJsonNode() }

    val spec: SpecKind by lazy { SpecRecognizer.recognize(root) }

    val isSpec: Boolean get() = spec != SpecKind.None

    fun range(node: SyntaxNode): Range = lines.range(node.start, node.end)
    fun range(start: Int, end: Int): Range = lines.range(start, end)
    fun offset(position: Position): Int = lines.offset(position)
    fun position(offset: Int): Position = lines.position(offset)

    /** Expanded schemas describing the value at [path], or empty for files that are not AsyncAPI. */
    fun schemaFactsAt(path: DocumentPath): SchemaFacts {
        val rootUri = spec.schemaUriOrNull ?: return SchemaFacts(emptyList())
        val rootSchema = SchemaStore.root(rootUri) ?: return SchemaFacts(emptyList())
        return SchemaFacts(SchemaNavigator.schemasAt(rootSchema, path, json))
    }

    /** Node addressed by a JSON pointer such as `/components/servers/prod`. */
    fun nodeAtPointer(pointer: String): SyntaxNode? = root?.find(DocumentPath.ofJsonPointer(pointer))

    companion object {
        fun detectFormat(uri: String, languageId: String?, text: String): DocumentFormat {
            val path = uri.substringBefore('?').substringBefore('#').lowercase()
            return when {
                path.endsWith(".json") || path.endsWith(".avsc") -> DocumentFormat.JSON
                path.endsWith(".yaml") || path.endsWith(".yml") -> DocumentFormat.YAML
                languageId == "json" || languageId == "jsonc" -> DocumentFormat.JSON
                languageId == "yaml" -> DocumentFormat.YAML
                text.trimStart('﻿', ' ', '\t', '\r', '\n').let { it.startsWith("{") || it.startsWith("[") } ->
                    DocumentFormat.JSON
                else -> DocumentFormat.YAML
            }
        }
    }
}

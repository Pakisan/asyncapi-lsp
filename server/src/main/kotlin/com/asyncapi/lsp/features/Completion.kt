package com.asyncapi.lsp.features

import com.asyncapi.lsp.ServerContext
import com.asyncapi.lsp.documentpath.DocumentPath
import com.asyncapi.lsp.documentpath.PathSegment
import com.asyncapi.lsp.reference.JsonReferences
import com.asyncapi.lsp.reference.ReferenceUri
import com.asyncapi.lsp.reference.format.DocumentFormat
import com.asyncapi.lsp.semantics.Model
import com.asyncapi.lsp.semantics.RefKinds
import com.asyncapi.lsp.spec.ComponentType
import com.asyncapi.lsp.spec.SchemaFacts
import com.asyncapi.lsp.spec.SpecKind
import com.asyncapi.lsp.spec.SpecRecognizer
import com.asyncapi.lsp.syntax.ObjectNode
import com.asyncapi.lsp.syntax.ScalarNode
import com.asyncapi.lsp.workspace.ParsedDocument
import com.asyncapi.lsp.workspace.Uris
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.BooleanNode
import com.fasterxml.jackson.databind.node.TextNode
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionItemKind
import org.eclipse.lsp4j.CompletionItemLabelDetails
import org.eclipse.lsp4j.CompletionList
import org.eclipse.lsp4j.InsertTextFormat
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.jsonrpc.messages.Either
import java.nio.file.Files
import java.nio.file.Path

class Completion(private val context: ServerContext) {

    suspend fun complete(document: ParsedDocument, offset: Int): CompletionList {
        val items = mutableListOf<CompletionItem>()
        for (ctx in CompletionContext.at(document, offset)) {
            when (ctx.kind) {
                CompletionContext.Kind.KEY -> items += keys(document, ctx)
                CompletionContext.Kind.VALUE -> items += values(document, ctx, offset)
            }
        }
        if (document.root == null || document.text.isBlank()) items += templates(document)
        return CompletionList(false, items.distinctBy { it.label + "|" + it.kind })
    }

    // ---- keys ----------------------------------------------------------------------------------

    private fun keys(original: ParsedDocument, ctx: CompletionContext): List<CompletionItem> {
        val document = ctx.document
        val facts = document.schemaFactsAt(ctx.path)
        val items = mutableListOf<CompletionItem>()
        val required = facts.required

        if (ctx.path.isRoot && document.spec == SpecKind.None) {
            items += key(original, ctx, "asyncapi", "AsyncAPI version of this document", SchemaFacts(emptyList()), sort = "0", forceString = true)
            ComponentType.entries.forEach {
                items += key(original, ctx, it.marker, "Marks this file as a reusable ${it.kind.objectTitle}", SchemaFacts(emptyList()), sort = "1", forceString = true)
            }
            return items
        }

        facts.properties.entries.forEachIndexed { index, (name, schemas) ->
            if (name in ctx.existingKeys) return@forEachIndexed
            val propertyFacts = SchemaFacts(schemas.flatMap { com.asyncapi.lsp.spec.SchemaNavigator.expand(it, null) })
            if (propertyFacts.schemas.any { it.isFalse }) return@forEachIndexed
            val sort = (if (name in required) "0" else "1") + index.toString().padStart(3, '0')
            items += key(original, ctx, name, propertyFacts.description, propertyFacts, sort, required = name in required)
        }
        return items
    }

    private fun key(
        original: ParsedDocument,
        ctx: CompletionContext,
        name: String,
        description: String?,
        facts: SchemaFacts,
        sort: String,
        required: Boolean = false,
        forceString: Boolean = false,
    ): CompletionItem {
        val snippets = context.supportsSnippets
        val types = if (forceString) setOf("string") else facts.types
        val insert = buildString {
            if (original.format == DocumentFormat.JSON) {
                if (ctx.commaBefore) append(", ")
                append(if (ctx.quoted) "\"$name\"" else "\"$name\"")
                if (!ctx.hasColon) {
                    append(": ")
                    append(jsonSkeleton(types, snippets))
                }
                if (ctx.commaAfter) append(",")
            } else {
                append(if (needsYamlQuotes(name)) Texts.jsonString(name) else name)
                if (!ctx.hasColon) {
                    append(":")
                    append(yamlSkeleton(types, ctx.indent, snippets))
                }
            }
        }
        return CompletionItem(name).apply {
            kind = if ("object" in types || facts.properties.isNotEmpty()) CompletionItemKind.Module else CompletionItemKind.Property
            detail = typeLabel(facts, forceString)
            labelDetails = CompletionItemLabelDetails().apply {
                if (required) detail = " (required)"
                this.description = facts.objectTitle?.substringAfterLast(" - ")
            }
            description?.let { documentation = Either.forRight(Texts.markdown(it)) }
            sortText = sort + name
            filterText = if (original.format == DocumentFormat.JSON) "\"$name\"" else name
            textEdit = Either.forLeft(TextEdit(original.range(ctx.replaceStart, ctx.replaceEnd), insert))
            insertTextFormat = if (snippets) InsertTextFormat.Snippet else InsertTextFormat.PlainText
            if (facts.deprecated) tags = listOf(org.eclipse.lsp4j.CompletionItemTag.Deprecated)
        }
    }

    private fun jsonSkeleton(types: Set<String>, snippets: Boolean): String = when {
        types == setOf("object") -> if (snippets) "{\$1}" else "{}"
        types == setOf("array") -> if (snippets) "[\$1]" else "[]"
        types == setOf("string") -> if (snippets) "\"\$1\"" else "\"\""
        else -> if (snippets) "\$1" else ""
    }

    private fun yamlSkeleton(types: Set<String>, indent: String, snippets: Boolean): String {
        val child = "$indent  "
        return when {
            types == setOf("object") -> "\n$child" + (if (snippets) "\$1" else "")
            types == setOf("array") -> "\n$child- " + (if (snippets) "\$1" else "")
            else -> " " + (if (snippets) "\$1" else "")
        }
    }

    private fun needsYamlQuotes(name: String) = name.isEmpty() || name.first() in "!&*-?{}[],#|>@`\"'%" || name.contains(": ")

    private fun typeLabel(facts: SchemaFacts, forceString: Boolean): String? {
        if (forceString) return "string"
        val title = facts.objectTitle?.substringAfterLast(" - ")
        val types = facts.types.joinToString(" | ")
        return listOf(title, types.ifEmpty { null }).filterNotNull().joinToString(" · ").ifEmpty { null }
    }

    // ---- values --------------------------------------------------------------------------------

    private suspend fun values(original: ParsedDocument, ctx: CompletionContext, offset: Int): List<CompletionItem> {
        val document = ctx.document
        val last = (ctx.path.lastSegment as? PathSegment.Field)?.name
        if (last == JsonReferences.FIELD) return referenceValues(original, ctx)

        // Inside `{...}` of an address, host or pathname: parameter / variable names.
        templateNames(original, ctx, offset)?.let { return it }

        val values = mutableListOf<JsonNode>()
        val facts = document.schemaFactsAt(ctx.path)
        if (ctx.path.segments.size == 1 && last == "asyncapi") {
            SpecRecognizer.SUPPORTED_VERSIONS.reversed().forEach { values.add(TextNode(it)) }
        } else if (ctx.path.segments.size == 1 && last != null && ComponentType.byMarker(last) != null) {
            ComponentType.SUPPORTED_VERSIONS.reversed().forEach { values.add(TextNode(it)) }
        } else {
            values.addAll(facts.values)
            values.addAll(facts.examples)
            if ("boolean" in facts.types) {
                values.add(BooleanNode.TRUE)
                values.add(BooleanNode.FALSE)
            }
        }
        values.addAll(mapKeyValues(document, ctx.path))

        return values.distinct().mapIndexed { index, value ->
            val label = if (value.isTextual) value.asText() else value.toString()
            val literal = Texts.literal(value, original.format)
            CompletionItem(label).apply {
                kind = if (value.isTextual) CompletionItemKind.Value else CompletionItemKind.Constant
                sortText = index.toString().padStart(4, '0')
                val edit = if (original.format == DocumentFormat.JSON) {
                    (if (ctx.commaBefore) ", " else "") + literal + (if (ctx.commaAfter) "," else "")
                } else {
                    literal
                }
                filterText = if (ctx.quoted && original.format == DocumentFormat.JSON) "\"$label\"" else label
                textEdit = Either.forLeft(TextEdit(original.range(ctx.replaceStart, ctx.replaceEnd), edit))
                facts.description?.let { documentation = Either.forRight(Texts.markdown(it)) }
            }
        }
    }

    /** v2 `channels.*.servers` items name servers; suggest the declared names. */
    private fun mapKeyValues(document: ParsedDocument, path: DocumentPath): List<JsonNode> {
        val segments = path.segments
        if (document.spec.majorVersion != 2 || segments.size != 4) return emptyList()
        if ((segments[0] as? PathSegment.Field)?.name != "channels" || (segments[2] as? PathSegment.Field)?.name != "servers") return emptyList()
        val root = document.root as? ObjectNode ?: return emptyList()
        return (root.property("servers")?.value as? ObjectNode)?.properties?.map { TextNode(it.name) }.orEmpty()
    }

    private fun templateNames(original: ParsedDocument, ctx: CompletionContext, offset: Int): List<CompletionItem>? {
        val scalar = ctx.valueNode as? ScalarNode ?: return null
        val text = Texts.slice(original, scalar.contentStart, offset)
        val open = text.lastIndexOf('{')
        if (open < 0 || text.indexOf('}', open) >= 0) return null
        val names = Signature.templateTargets(original, scalar) ?: return null
        val start = scalar.contentStart + open + 1
        var end = offset
        while (end < original.text.length && original.text[end] != '}' && original.text[end] !in "\"'\n") end++
        return names.map { (name, description) ->
            CompletionItem(name).apply {
                kind = CompletionItemKind.Variable
                description?.let { documentation = Either.forRight(Texts.markdown(it)) }
                textEdit = Either.forLeft(TextEdit(original.range(start, end), name))
            }
        }
    }

    // ---- $ref values ---------------------------------------------------------------------------

    private suspend fun referenceValues(original: ParsedDocument, ctx: CompletionContext): List<CompletionItem> {
        val typed = ctx.typed
        val holder = ctx.path.parent
        val expected = RefKinds.expectedAt(holder, original.spec)
        val items = mutableListOf<CompletionItem>()

        fun add(value: String, kind: CompletionItemKind, detail: String?, sort: String) {
            val literal = if (original.format == DocumentFormat.JSON) Texts.jsonString(value) else Texts.yamlString(value)
            items += CompletionItem(value).apply {
                this.kind = kind
                this.detail = detail
                sortText = sort + value
                filterText = if (ctx.quoted && original.format == DocumentFormat.JSON) "\"$value\"" else value
                textEdit = Either.forLeft(TextEdit(original.range(ctx.replaceStart, ctx.replaceEnd), literal))
            }
        }

        val location = typed.substringBefore('#', typed)
        if (!typed.contains('#') || location.isEmpty()) {
            // Local definitions, the expected kind first.
            Model.definitions(original).forEach { definition ->
                val pointer = "#" + definition.pointer
                if (definition.path == holder) return@forEach
                val matches = expected == null || definition.kind == expected
                add(pointer, CompletionItemKind.Reference, definition.kind.title, if (matches) "0" else "2")
            }
            (original.root as? ObjectNode)?.let { root ->
                (root.property("components")?.value as? ObjectNode)?.properties?.forEach { section ->
                    (section.value as? ObjectNode)?.properties?.forEach { entry ->
                        val pointer = "#" + entry.path.asJsonPointer()
                        if (items.none { it.label == pointer }) add(pointer, CompletionItemKind.Reference, section.name, "1")
                    }
                }
            }
        }
        if (!typed.contains('#')) {
            items += fileItems(original, ctx, typed)
        } else if (location.isNotEmpty()) {
            items += pointerItems(original, ctx, typed)
        }
        return items
    }

    /** Relative paths of sibling files and folders, JSON/YAML/Avro first. */
    private fun fileItems(original: ParsedDocument, ctx: CompletionContext, typed: String): List<CompletionItem> {
        val base = Uris.pathOf(original.uri)?.parent ?: return emptyList()
        if (typed.startsWith("http:") || typed.startsWith("https:")) return emptyList()
        val folderPart = typed.substringBeforeLast('/', "")
        val folder = runCatching { base.resolve(folderPart).normalize() }.getOrNull() ?: return emptyList()
        if (!Files.isDirectory(folder)) return emptyList()
        val self = Uris.pathOf(original.uri)
        val entries = runCatching { Files.list(folder).use { stream -> stream.limit(500).toList() } }.getOrDefault(emptyList<Path>())
        return entries.filter { it != self && !it.fileName.toString().startsWith(".") }.mapNotNull { path ->
            val name = path.fileName.toString()
            val isDirectory = Files.isDirectory(path)
            val priority = when {
                isDirectory -> "1"
                FILE_EXTENSIONS.any { name.lowercase().endsWith(it) } -> "0"
                else -> return@mapNotNull null
            }
            val prefix = if (folderPart.isEmpty()) "./" else "$folderPart/"
            val value = prefix + name + if (isDirectory) "/" else ""
            val literal = if (original.format == DocumentFormat.JSON) Texts.jsonString(value) else Texts.yamlString(value)
            CompletionItem(value).apply {
                kind = if (isDirectory) CompletionItemKind.Folder else CompletionItemKind.File
                sortText = "3$priority$name"
                filterText = if (ctx.quoted && original.format == DocumentFormat.JSON) "\"$value\"" else value
                textEdit = Either.forLeft(TextEdit(original.range(ctx.replaceStart, ctx.replaceEnd), literal))
                if (isDirectory) command = org.eclipse.lsp4j.Command("", "editor.action.triggerSuggest")
            }
        }
    }

    /** Port of the plugin's `PointerCompletionVariants`: children of the pointer typed so far. */
    private suspend fun pointerItems(original: ParsedDocument, ctx: CompletionContext, typed: String): List<CompletionItem> {
        val location = typed.substringBefore('#')
        val fragment = typed.substringAfter('#')
        val reference = runCatching { ReferenceUri.parse("$location#") }.getOrNull() ?: return emptyList()
        val identity = runCatching { com.asyncapi.lsp.reference.ReferenceIdentity.of(original.javaUri, reference) }.getOrNull() ?: return emptyList()
        val target = context.references.documentAt(identity.documentUri) ?: return emptyList()
        val parentPointer = fragment.substringBeforeLast('/', "")
        val typedStep = fragment.substringAfterLast('/', "")
        val parent = target.root?.find(DocumentPath.ofJsonPointer(parentPointer))?.resolveAlias() ?: return emptyList()
        val children: List<Pair<String, Boolean>> = when (parent) {
            is ObjectNode -> parent.properties.map { it.name to (it.value is ObjectNode || it.value is com.asyncapi.lsp.syntax.ArrayNode) }
            is com.asyncapi.lsp.syntax.ArrayNode -> parent.items.indices.map { it.toString() to true }
            else -> emptyList()
        }
        return children
            .filter { (name, _) -> name.contains(typedStep, ignoreCase = true) }
            .sortedBy { (_, container) -> if (container) 0 else 1 }
            .map { (name, container) ->
                val escaped = name.replace("~", "~0").replace("/", "~1")
                val value = "$location#$parentPointer/$escaped"
                val literal = if (original.format == DocumentFormat.JSON) Texts.jsonString(value) else Texts.yamlString(value)
                CompletionItem(value).apply {
                    kind = if (container) CompletionItemKind.Module else CompletionItemKind.Field
                    filterText = if (ctx.quoted && original.format == DocumentFormat.JSON) "\"$value\"" else value
                    textEdit = Either.forLeft(TextEdit(original.range(ctx.replaceStart, ctx.replaceEnd), literal))
                }
            }
    }

    // ---- new documents -------------------------------------------------------------------------

    private fun templates(document: ParsedDocument): List<CompletionItem> {
        val snippets = context.supportsSnippets
        val range = document.range(0, document.text.length)
        fun item(label: String, json: String, yaml: String) = CompletionItem(label).apply {
            kind = CompletionItemKind.Snippet
            sortText = "!$label"
            val text = if (document.format == DocumentFormat.JSON) json else yaml
            textEdit = Either.forLeft(TextEdit(range, if (snippets) text else text.replace(Regex("\\$\\{\\d+:([^}]*)}"), "$1").replace(Regex("\\$\\d"), "")))
            insertTextFormat = if (snippets) InsertTextFormat.Snippet else InsertTextFormat.PlainText
        }
        return listOf(
            item(
                "AsyncAPI 3.0.0 document",
                "{\n  \"asyncapi\": \"3.0.0\",\n  \"info\": {\n    \"title\": \"\${1:My API}\",\n    \"version\": \"\${2:1.0.0}\"\n  },\n  \"channels\": {\$0},\n  \"operations\": {}\n}\n",
                "asyncapi: 3.0.0\ninfo:\n  title: \${1:My API}\n  version: \${2:1.0.0}\nchannels: {\$0}\noperations: {}\n",
            ),
            item(
                "AsyncAPI 2.6.0 document",
                "{\n  \"asyncapi\": \"2.6.0\",\n  \"info\": {\n    \"title\": \"\${1:My API}\",\n    \"version\": \"\${2:1.0.0}\"\n  },\n  \"channels\": {\$0}\n}\n",
                "asyncapi: 2.6.0\ninfo:\n  title: \${1:My API}\n  version: \${2:1.0.0}\nchannels: {\$0}\n",
            ),
        ) + ComponentType.entries.map {
            item(
                "AsyncAPI ${it.kind.title} component",
                "{\n  \"${it.marker}\": \"3.0.0\"\$0\n}\n",
                "${it.marker}: 3.0.0\n\$0\n",
            )
        }
    }

    private companion object {
        val FILE_EXTENSIONS = listOf(".json", ".yaml", ".yml", ".avsc")
    }
}

package com.asyncapi.lsp.features

import com.asyncapi.lsp.ServerContext
import com.asyncapi.lsp.documentpath.DocumentPath
import com.asyncapi.lsp.documentpath.PathSegment
import com.asyncapi.lsp.reference.ReferenceKind
import com.asyncapi.lsp.reference.ReferenceResolution
import com.asyncapi.lsp.reference.ReferenceUri
import com.asyncapi.lsp.reference.format.DocumentFormat
import com.asyncapi.lsp.semantics.Model
import com.asyncapi.lsp.semantics.RefKinds
import com.asyncapi.lsp.spec.ComponentType
import com.asyncapi.lsp.spec.ObjectKind
import com.asyncapi.lsp.spec.SchemaNavigator
import com.asyncapi.lsp.spec.SpecKind
import com.asyncapi.lsp.spec.SpecRecognizer
import com.asyncapi.lsp.syntax.ObjectNode
import com.asyncapi.lsp.syntax.PropertyNode
import com.asyncapi.lsp.syntax.ScalarNode
import com.asyncapi.lsp.workspace.ParsedDocument
import com.asyncapi.lsp.workspace.Uris
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode as JsonObjectNode
import com.google.gson.JsonObject
import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.CodeActionKind
import org.eclipse.lsp4j.Command
import org.eclipse.lsp4j.CreateFile
import org.eclipse.lsp4j.CreateFileOptions
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.FormattingOptions
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ResourceOperation
import org.eclipse.lsp4j.TextDocumentEdit
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.jsonrpc.messages.Either

/** Quick fixes for our diagnostics, refactorings at the caret, and whole-file source actions. */
class CodeActions(private val context: ServerContext, private val formatting: Formatting) {

    suspend fun actions(document: ParsedDocument, range: Range, diagnostics: List<Diagnostic>, only: List<String>?): List<CodeAction> {
        val result = mutableListOf<CodeAction>()
        fun wanted(kind: String) = only.isNullOrEmpty() || only.any { kind == it || kind.startsWith("$it.") }

        if (wanted(CodeActionKind.QuickFix)) {
            diagnostics.filter { it.source == Diagnostics.SOURCE }.forEach { result += quickFixes(document, it) }
        }
        val offset = document.offset(range.start)
        if (wanted(CodeActionKind.Refactor)) {
            result += refactorings(document, offset)
        }
        if (wanted(CodeActionKind.Source)) {
            result += sourceActions(document)
        }
        return result
    }

    // ---- quick fixes ---------------------------------------------------------------------------

    private fun quickFixes(document: ParsedDocument, diagnostic: Diagnostic): List<CodeAction> {
        val data = (diagnostic.data as? JsonObject) ?: runCatching { com.google.gson.JsonParser.parseString(diagnostic.data.toString()).asJsonObject }.getOrNull()
        return when (diagnostic.code?.left) {
            Codes.SCHEMA_REQUIRED -> {
                val property = data?.get("property")?.asString ?: return emptyList()
                val pointer = data.get("pointer")?.asString ?: return emptyList()
                val obj = document.nodeAtPointer(pointer)?.resolveAlias() as? ObjectNode ?: return emptyList()
                val value = defaultValue(document, obj.path.field(property))
                listOf(fix("Add missing property '$property'", diagnostic, document, listOf(Edits.insertProperty(document, obj, property, value)), preferred = true))
            }
            Codes.SCHEMA_ADDITIONAL -> {
                val name = data?.get("property")?.asString ?: return emptyList()
                val pointer = data.get("pointer")?.asString ?: return emptyList()
                val obj = document.nodeAtPointer(pointer)?.resolveAlias() as? ObjectNode ?: return emptyList()
                val property = obj.property(name) ?: return emptyList()
                val actions = mutableListOf<CodeAction>()
                val allowed = document.schemaFactsAt(obj.path).properties.keys - obj.properties.map { it.name }.toSet()
                allowed.map { it to distance(it.lowercase(), name.lowercase()) }
                    .filter { (candidate, d) -> d <= maxOf(2, name.length / 3) || candidate.startsWith(name, ignoreCase = true) }
                    .sortedBy { it.second }
                    .take(3)
                    .forEachIndexed { i, (candidate, _) ->
                        actions += fix("Change to '$candidate'", diagnostic, document, listOf(Edits.renameKey(document, property.key, candidate)), preferred = i == 0)
                    }
                actions += fix("Remove property '$name'", diagnostic, document, listOf(Edits.removeProperty(document, property)))
                actions
            }
            Codes.UNSUPPORTED_VERSION -> {
                val node = document.root?.nodeAt(document.offset(diagnostic.range.start)) as? ScalarNode ?: return emptyList()
                val versions = if (document.spec is SpecKind.Component) ComponentType.SUPPORTED_VERSIONS else SpecRecognizer.SUPPORTED_VERSIONS
                versions.reversed().take(3).mapIndexed { i, version ->
                    fix("Change version to $version", diagnostic, document, listOf(Edits.replaceString(document, node, version)), preferred = i == 0)
                }
            }
            Codes.REF_LOCAL_MISSING -> {
                val raw = data?.get("ref")?.asString ?: return emptyList()
                val path = DocumentPath.ofJsonPointer(raw.substringAfter('#'))
                val segments = path.segments.map { (it as? PathSegment.Field)?.name ?: return emptyList() }
                if (segments.isEmpty()) return emptyList()
                val site = Model.refSiteAt(document, document.offset(diagnostic.range.start))
                val expected = site?.let { RefKinds.expectedAt(it.holderPath, document.spec) }
                val edit = Edits.insertAtPath(document, segments, skeleton(document, expected, path)) ?: return emptyList()
                listOf(fix("Create '$raw'", diagnostic, document, listOf(edit), preferred = true))
            }
            Codes.REF_HOST_UNDECIDED, Codes.REF_HOST_DENIED -> {
                val host = data?.get("host")?.asString ?: return emptyList()
                listOf(
                    CodeAction("Allow references to $host for this session").apply {
                        kind = CodeActionKind.QuickFix
                        this.diagnostics = listOf(diagnostic)
                        command = Command("Allow host", COMMAND_ALLOW_HOST, listOf(host))
                        isPreferred = true
                    },
                    CodeAction("Deny references to $host for this session").apply {
                        kind = CodeActionKind.QuickFix
                        this.diagnostics = listOf(diagnostic)
                        command = Command("Deny host", COMMAND_DENY_HOST, listOf(host))
                    },
                )
            }
            Codes.REF_FORMAT -> {
                val site = Model.refSiteAt(document, document.offset(diagnostic.range.start)) ?: return emptyList()
                listOfNotNull(convertReferencedFile(document, site.raw, site.value, diagnostic))
            }
            else -> emptyList()
        }
    }

    /** JSON document referencing YAML: write a JSON copy next to the YAML file and point at it. */
    private fun convertReferencedFile(document: ParsedDocument, raw: String, value: ScalarNode, diagnostic: Diagnostic): CodeAction? {
        val reference = runCatching { ReferenceUri.parse(raw) }.getOrNull() ?: return null
        if (reference.kind != ReferenceKind.FILE) return null
        val location = reference.location ?: return null
        val sourcePath = Uris.pathOf(document.uri)?.resolveSibling(location)?.normalize() ?: return null
        val source = context.document(Uris.fromPath(sourcePath)) ?: return null
        val tree = source.json ?: return null
        val newLocation = location.substringBeforeLast('.') + ".json"
        val newPath = sourcePath.resolveSibling(sourcePath.fileName.toString().substringBeforeLast('.') + ".json")
        val newUri = Uris.fromPath(newPath)
        val newRaw = newLocation + (if (raw.contains('#')) "#" + raw.substringAfter('#') else "")
        val edit = WorkspaceEdit(
            listOf(
                Either.forRight<TextDocumentEdit, ResourceOperation>(CreateFile(newUri, CreateFileOptions(false, true))),
                Either.forLeft(docEdit(newUri, null, listOf(TextEdit(zero(), Texts.write(tree, DocumentFormat.JSON) + "\n")))),
                Either.forLeft(docEdit(document.uri, null, listOf(Edits.replaceString(document, value, newRaw)))),
            ),
        )
        return CodeAction("Convert '${sourcePath.fileName}' to JSON and reference the copy").apply {
            kind = CodeActionKind.QuickFix
            this.diagnostics = listOf(diagnostic)
            this.edit = edit
        }
    }

    // ---- refactorings --------------------------------------------------------------------------

    private suspend fun refactorings(document: ParsedDocument, offset: Int): List<CodeAction> {
        val result = mutableListOf<CodeAction>()
        val root = document.root as? ObjectNode ?: return result

        // Inline a $ref.
        Model.refSiteAt(document, offset)?.let { site ->
            val holder = site.property.parent as? ObjectNode
            val holderProperty = holder?.parent as? PropertyNode
            if (holder != null && holderProperty != null && holder.properties.size == 1) {
                val resolution = context.references.resolve(document, site.raw)
                val content = (resolution as? ReferenceResolution.Resolved)?.content?.tree
                if (content != null) {
                    result += refactor("Inline reference", CodeActionKind.RefactorInline, document, listOf(Edits.replaceValue(document, holderProperty, content)))
                }
            }
        }

        // Extract an inline object into components (and into a component file).
        val node = document.root?.nodeAt(offset)
        val property = when {
            node is ScalarNode && node.isKey -> node.parent as PropertyNode
            node is PropertyNode -> node
            else -> null
        } ?: return result
        val value = property.value?.resolveAlias() as? ObjectNode ?: return result
        if (value.property("\$ref") != null || document.spec !is SpecKind.Document) return result
        val path = property.path
        if ((path.segments.firstOrNull() as? PathSegment.Field)?.name == "components") return result
        val kind = RefKinds.kindsAt(path, document.spec).firstOrNull() ?: return result
        val section = componentSection(kind, document.spec.majorVersion) ?: return result
        val existing = (root.property("components")?.value as? ObjectNode)?.property(section)?.value as? ObjectNode
        var name = property.name
        var suffix = 2
        while (existing?.property(name) != null) name = property.name + suffix++
        val pointer = "#/components/$section/" + name.replace("~", "~0").replace("/", "~1")
        val referenceValue = JsonNodeFactory.instance.objectNode().put("\$ref", pointer)
        val insert = Edits.insertAtPath(document, listOf("components", section, name), value.toJsonNode())
        if (insert != null) {
            result += refactor(
                "Extract to components.$section.$name", CodeActionKind.RefactorExtract, document,
                listOf(Edits.replaceValue(document, property, referenceValue), insert),
            )
        }

        ComponentType.entries.firstOrNull { it.kind == kind }?.let { type ->
            if (document.spec.majorVersion < 3) return@let
            val base = Uris.pathOf(document.uri) ?: return@let
            val extension = if (document.format == DocumentFormat.JSON) "json" else "yaml"
            val fileName = name.replace(Regex("[^A-Za-z0-9._-]"), "-") + "." + extension
            val newUri = Uris.fromPath(base.resolveSibling(fileName))
            val content = JsonNodeFactory.instance.objectNode().put(type.marker, (document.spec as SpecKind.Document).version.takeIf { it.startsWith("3") } ?: "3.0.0")
            content.setAll<JsonNode>(value.toJsonNode() as JsonObjectNode)
            val fileRef = JsonNodeFactory.instance.objectNode().put("\$ref", "./$fileName")
            result += CodeAction("Extract to component file $fileName").apply {
                this.kind = CodeActionKind.RefactorExtract
                edit = WorkspaceEdit(
                    listOf(
                        Either.forRight<TextDocumentEdit, ResourceOperation>(CreateFile(newUri, CreateFileOptions(false, true))),
                        Either.forLeft(docEdit(newUri, null, listOf(TextEdit(zero(), Texts.write(content, document.format) + "\n")))),
                        Either.forLeft(docEdit(document.uri, document.version.takeIf { it >= 0 }, listOf(Edits.replaceValue(document, property, fileRef)))),
                    ),
                )
            }
        }
        return result
    }

    private fun componentSection(kind: ObjectKind, major: Int): String? = when (kind) {
        ObjectKind.SERVER -> "servers"
        ObjectKind.SERVER_VARIABLE -> "serverVariables"
        ObjectKind.CHANNEL -> "channels"
        ObjectKind.PARAMETER -> "parameters"
        ObjectKind.OPERATION -> if (major >= 3) "operations" else null
        ObjectKind.OPERATION_TRAIT -> "operationTraits"
        ObjectKind.OPERATION_REPLY -> "replies"
        ObjectKind.OPERATION_REPLY_ADDRESS -> "replyAddresses"
        ObjectKind.MESSAGE -> "messages"
        ObjectKind.MESSAGE_TRAIT -> "messageTraits"
        ObjectKind.CORRELATION_ID -> "correlationIds"
        ObjectKind.SCHEMA -> "schemas"
        ObjectKind.SECURITY_SCHEME -> "securitySchemes"
        ObjectKind.TAG -> if (major >= 3) "tags" else null
        ObjectKind.EXTERNAL_DOCS -> if (major >= 3) "externalDocs" else null
        ObjectKind.SERVER_BINDINGS -> "serverBindings"
        ObjectKind.CHANNEL_BINDINGS -> "channelBindings"
        ObjectKind.OPERATION_BINDINGS -> "operationBindings"
        ObjectKind.MESSAGE_BINDINGS -> "messageBindings"
        else -> null
    }

    // ---- source actions ------------------------------------------------------------------------

    private fun sourceActions(document: ParsedDocument): List<CodeAction> {
        if (document.root == null || document.syntaxProblems.isNotEmpty()) return emptyList()
        val result = mutableListOf<CodeAction>()
        val tree = document.json ?: return result
        val path = Uris.pathOf(document.uri)
        if (path != null) {
            val target = if (document.format == DocumentFormat.JSON) DocumentFormat.YAML else DocumentFormat.JSON
            val extension = if (target == DocumentFormat.JSON) "json" else "yaml"
            val newUri = Uris.fromPath(path.resolveSibling(path.fileName.toString().substringBeforeLast('.') + "." + extension))
            result += CodeAction("Convert to ${target.name} (new file)").apply {
                kind = "${CodeActionKind.Source}.convert"
                edit = WorkspaceEdit(
                    listOf(
                        Either.forRight<TextDocumentEdit, ResourceOperation>(CreateFile(newUri, CreateFileOptions(false, true))),
                        Either.forLeft(docEdit(newUri, null, listOf(TextEdit(zero(), Texts.write(tree, target) + "\n")))),
                    ),
                )
            }
        }
        if (document.isSpec && document.format == DocumentFormat.JSON) {
            val edits = formatting.format(document, FormattingOptions(Edits.indentUnit(document).length.coerceAtLeast(2), true), sortKeys = true)
            if (edits.isNotEmpty()) {
                result += CodeAction("Sort keys in specification order").apply {
                    kind = "${CodeActionKind.Source}.sortKeys"
                    edit = WorkspaceEdit(mapOf(document.uri to edits))
                }
            }
        }
        return result
    }

    // ---- helpers -------------------------------------------------------------------------------

    /** A starting value for a new property, from its schema. */
    private fun defaultValue(document: ParsedDocument, path: DocumentPath): JsonNode {
        val facts = document.schemaFactsAt(path)
        facts.schemas.firstNotNullOfOrNull { it.node.get("default") }?.let { return it }
        facts.values.firstOrNull()?.let { return it }
        return when {
            "object" in facts.types -> JsonNodeFactory.instance.objectNode()
            "array" in facts.types -> JsonNodeFactory.instance.arrayNode()
            "boolean" in facts.types -> JsonNodeFactory.instance.booleanNode(false)
            "integer" in facts.types || "number" in facts.types -> JsonNodeFactory.instance.numberNode(0)
            else -> JsonNodeFactory.instance.textNode("")
        }
    }

    /** A minimal object of [kind] with its required properties, for "create missing component". */
    private fun skeleton(document: ParsedDocument, kind: ObjectKind?, path: DocumentPath): JsonNode {
        val obj = JsonNodeFactory.instance.objectNode()
        val schema = kind?.let { RefKinds.schemaFor(it, document.spec) }?.let { com.asyncapi.lsp.spec.SchemaStore.root(it) }
        val facts = if (schema != null) com.asyncapi.lsp.spec.SchemaFacts(SchemaNavigator.expand(schema, obj)) else document.schemaFactsAt(path)
        facts.required.filter { it != "\$ref" }.forEach { name ->
            val types = com.asyncapi.lsp.spec.SchemaFacts(facts.properties[name].orEmpty().flatMap { SchemaNavigator.expand(it, null) }).types
            obj.set<JsonNode>(
                name,
                when {
                    "object" in types -> JsonNodeFactory.instance.objectNode()
                    "array" in types -> JsonNodeFactory.instance.arrayNode()
                    else -> JsonNodeFactory.instance.textNode("")
                },
            )
        }
        return obj
    }

    private fun fix(title: String, diagnostic: Diagnostic, document: ParsedDocument, edits: List<TextEdit>, preferred: Boolean = false) =
        CodeAction(title).apply {
            kind = CodeActionKind.QuickFix
            diagnostics = listOf(diagnostic)
            edit = WorkspaceEdit(mapOf(document.uri to edits))
            isPreferred = preferred
        }

    private fun refactor(title: String, kind: String, document: ParsedDocument, edits: List<TextEdit>) = CodeAction(title).apply {
        this.kind = kind
        edit = WorkspaceEdit(mapOf(document.uri to edits))
    }

    private fun docEdit(uri: String, version: Int?, edits: List<TextEdit>) =
        TextDocumentEdit(VersionedTextDocumentIdentifier(uri, version), edits.map { Either.forLeft<TextEdit, org.eclipse.lsp4j.SnippetTextEdit>(it) })

    private fun zero() = Range(org.eclipse.lsp4j.Position(0, 0), org.eclipse.lsp4j.Position(0, 0))

    private fun distance(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var previous = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val temp = dp[j]
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, previous + if (a[i - 1] == b[j - 1]) 0 else 1)
                previous = temp
            }
        }
        return dp[b.length]
    }

    companion object {
        const val COMMAND_ALLOW_HOST = "asyncapi.allowHost"
        const val COMMAND_DENY_HOST = "asyncapi.denyHost"
        const val COMMAND_REVALIDATE = "asyncapi.revalidate"
    }
}

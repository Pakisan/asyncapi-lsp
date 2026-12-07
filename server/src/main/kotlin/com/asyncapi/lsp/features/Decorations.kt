package com.asyncapi.lsp.features

import com.asyncapi.lsp.ServerContext
import com.asyncapi.lsp.documentpath.DocumentPath
import com.asyncapi.lsp.reference.ReferenceIdentity
import com.asyncapi.lsp.reference.ReferenceKind
import com.asyncapi.lsp.reference.ReferenceResolution
import com.asyncapi.lsp.reference.ReferenceUri
import com.asyncapi.lsp.semantics.Model
import com.asyncapi.lsp.semantics.RefKinds
import com.asyncapi.lsp.semantics.obj
import com.asyncapi.lsp.semantics.scalar
import com.asyncapi.lsp.spec.ObjectKind
import com.asyncapi.lsp.spec.SpecKind
import com.asyncapi.lsp.syntax.ObjectNode
import com.asyncapi.lsp.syntax.PropertyNode
import com.asyncapi.lsp.syntax.ScalarNode
import com.asyncapi.lsp.workspace.ParsedDocument
import com.asyncapi.lsp.workspace.targetKey
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import kotlinx.coroutines.withTimeoutOrNull
import org.eclipse.lsp4j.CodeLens
import org.eclipse.lsp4j.Command
import org.eclipse.lsp4j.DocumentLink
import org.eclipse.lsp4j.InlayHint
import org.eclipse.lsp4j.InlayHintKind
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TypeHierarchyItem
import org.eclipse.lsp4j.jsonrpc.messages.Either

/** Document links, inlay hints, code lenses and the trait type hierarchy. */
class Decorations(private val context: ServerContext, private val navigation: Navigation) {

    // ---- document links ------------------------------------------------------------------------

    fun documentLinks(document: ParsedDocument): List<DocumentLink> {
        val links = mutableListOf<DocumentLink>()
        for (site in Model.refSites(document)) {
            val reference = runCatching { ReferenceUri.parse(site.raw) }.getOrNull() ?: continue
            if (reference.kind == ReferenceKind.LOCAL) continue
            val identity = runCatching { ReferenceIdentity.of(document.javaUri, reference) }.getOrNull() ?: continue
            var target = identity.documentUri.toString()
            if (reference.kind == ReferenceKind.FILE && identity.pointer.isNotEmpty()) {
                context.document(target)?.let { targetDocument ->
                    targetDocument.nodeAtPointer(identity.pointer)?.let { node ->
                        val position = targetDocument.position((node.parent as? PropertyNode)?.key?.start ?: node.start)
                        target += "#L${position.line + 1},${position.character + 1}"
                    }
                }
            }
            val end = site.value.contentStart + (reference.location?.length ?: 0)
            links += DocumentLink(document.range(site.value.contentStart, end.coerceAtMost(site.value.contentEnd)), target, null, "Open ${reference.location}")
        }
        document.root?.walk { node ->
            if (node is PropertyNode && node.name in URL_FIELDS) {
                val value = node.value as? ScalarNode ?: return@walk
                val url = value.stringValue ?: return@walk
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    links += DocumentLink(document.range(value.contentStart, value.contentEnd), url, null, url)
                }
            }
        }
        return links
    }

    // ---- inlay hints ---------------------------------------------------------------------------

    suspend fun inlayHints(document: ParsedDocument, range: Range): List<InlayHint> {
        val start = document.offset(range.start)
        val end = document.offset(range.end)
        val settings = context.settings
        val hints = mutableListOf<InlayHint>()

        if (settings.inlayReferenceTargets) {
            for (site in Model.refSites(document)) {
                if (site.value.end < start || site.value.start > end) continue
                val resolution = withTimeoutOrNull(3_000) { context.references.resolve(document, site.raw) } ?: continue
                if (resolution !is ReferenceResolution.Resolved) continue
                val target = resolution.target ?: continue
                val targetDocument = context.references.documentAt(target.documentUri)
                val kinds = RefKinds.kindsAt(DocumentPath.ofJsonPointer(target.pointer), targetDocument?.spec?.takeIf { it != SpecKind.None } ?: document.spec)
                val kind = kinds.firstOrNull() ?: RefKinds.expectedAt(site.holderPath, document.spec)
                val title = resolution.content.tree?.get("title")?.asText()?.takeIf { it.isNotBlank() }
                    ?: resolution.content.tree?.get("name")?.asText()?.takeIf { it.isNotBlank() }
                val label = listOfNotNull(kind?.title, title?.let { "\"$it\"" }).joinToString(" ")
                if (label.isEmpty()) continue
                hints += InlayHint(document.position(site.value.end), Either.forLeft(" → $label")).apply {
                    kind?.let { this.kind = InlayHintKind.Type }
                    paddingLeft = false
                }
            }
        }

        val root = document.root as? ObjectNode ?: return hints
        if (settings.inlayServerVariables) {
            root.obj("servers")?.properties?.forEach { server ->
                val serverObj = server.value as? ObjectNode ?: return@forEach
                val variables = serverObj.obj("variables") ?: return@forEach
                for (field in listOf("host", "pathname", "url")) {
                    val scalar = serverObj.scalar(field) ?: continue
                    if (scalar.end < start || scalar.start > end) continue
                    val text = scalar.stringValue ?: continue
                    if (scalar.raw.length - (if (scalar.quoted) 2 else 0) != text.length) continue
                    Regex("\\{([^{}]+)}").findAll(text).forEach { match ->
                        val default = (variables.obj(match.groupValues[1])?.scalar("default"))?.value ?: return@forEach
                        hints += InlayHint(document.position(scalar.contentStart + match.range.last + 1), Either.forLeft("=$default")).apply {
                            kind = InlayHintKind.Parameter
                        }
                    }
                }
            }
        }

        if (settings.inlayContentTypes && document.spec is SpecKind.Document) {
            val defaultContentType = root.scalar("defaultContentType")?.stringValue
            if (defaultContentType != null) {
                Model.definitions(document).filter { it.kind == ObjectKind.MESSAGE }.forEach { definition ->
                    val message = definition.property.value as? ObjectNode ?: return@forEach
                    if (message.property("contentType") != null || message.property("\$ref") != null) return@forEach
                    if (definition.property.key.end < start || definition.property.key.start > end) return@forEach
                    hints += InlayHint(document.position(definition.property.key.end), Either.forLeft(" $defaultContentType")).apply {
                        kind = InlayHintKind.Type
                        tooltip = Either.forLeft("contentType inherited from defaultContentType")
                    }
                }
            }
        }
        return hints
    }

    // ---- code lens -----------------------------------------------------------------------------

    fun codeLenses(document: ParsedDocument): List<CodeLens> {
        if (!context.settings.codeLens || !document.isSpec) return emptyList()
        context.index.update(document)
        val lenses = mutableListOf<CodeLens>()
        for (definition in Model.definitions(document)) {
            val key = targetKey(document.uri, definition.pointer)
            val references = context.index.referencesTo(key)
            val range = document.range(definition.property.key)
            val position = range.start
            if (references.isNotEmpty() || definition.path.segments.size >= 3) {
                val locations = references.map { Location(it.uri, it.range) }
                lenses += CodeLens(range, showReferences(plural(references.size, "reference"), document.uri, position, locations), null)
            }
            if (definition.kind == ObjectKind.CHANNEL || definition.kind == ObjectKind.MESSAGE) {
                val owners = references.mapNotNull { navigation.owner(it) }.distinctBy { it.uri + it.range }
                if (owners.isNotEmpty()) {
                    lenses += CodeLens(range, showReferences(plural(owners.size, "operation"), document.uri, position, owners), null)
                }
            }
        }
        return lenses
    }

    private fun plural(count: Int, noun: String) = "$count $noun${if (count == 1) "" else "s"}"

    /** Client-side command (the VS Code extension maps it onto `editor.action.showReferences`). */
    private fun showReferences(title: String, uri: String, position: org.eclipse.lsp4j.Position, locations: List<Location>): Command {
        val json = JsonArray().apply {
            add(JsonPrimitive(uri))
            add(JsonObject().apply { addProperty("line", position.line); addProperty("character", position.character) })
            add(JsonArray().apply {
                locations.forEach { location ->
                    add(JsonObject().apply {
                        addProperty("uri", location.uri)
                        add("range", JsonObject().apply {
                            add("start", JsonObject().apply { addProperty("line", location.range.start.line); addProperty("character", location.range.start.character) })
                            add("end", JsonObject().apply { addProperty("line", location.range.end.line); addProperty("character", location.range.end.character) })
                        })
                    })
                }
            })
        }
        return Command(title, SHOW_REFERENCES_COMMAND, json.toList())
    }

    // ---- type hierarchy ------------------------------------------------------------------------

    fun prepareTypeHierarchy(document: ParsedDocument, offset: Int): List<TypeHierarchyItem> {
        val node = document.root?.nodeAt(offset) as? ScalarNode
        val property = if (node?.isKey == true) node.parent as PropertyNode else null
        if (property != null) {
            val kinds = RefKinds.kindsAt(property.path, document.spec)
            val kind = kinds.firstOrNull { it in HIERARCHY_KINDS } ?: return emptyList()
            return listOf(item(document, property, kind))
        }
        val component = document.spec as? SpecKind.Component
        if (component != null && component.type.kind in HIERARCHY_KINDS) {
            val root = document.root ?: return emptyList()
            return listOf(
                TypeHierarchyItem(
                    document.uri.substringAfterLast('/'), Structure.symbolKind(component.type.kind), document.uri,
                    document.range(root), document.range(root.start, root.start),
                ).apply { data = itemData(targetKey(document.uri, ""), component.type.kind) },
            )
        }
        return emptyList()
    }

    /** Message/operation → the traits it applies. */
    suspend fun supertypes(item: TypeHierarchyItem): List<TypeHierarchyItem> {
        val (key, _) = parseData(item) ?: return emptyList()
        val document = context.document(key.substringBefore('#')) ?: return emptyList()
        val obj = document.nodeAtPointer(key.substringAfter('#'))?.resolveAlias() as? ObjectNode ?: return emptyList()
        val traits = (obj.property("traits")?.value as? com.asyncapi.lsp.syntax.ArrayNode)?.items ?: return emptyList()
        return traits.mapNotNull { trait ->
            val raw = ((trait as? ObjectNode)?.property("\$ref")?.value as? ScalarNode)?.stringValue
            if (raw == null) {
                val traitKind = if (obj.property("payload") != null || obj.property("headers") != null) ObjectKind.MESSAGE_TRAIT else ObjectKind.OPERATION_TRAIT
                return@mapNotNull TypeHierarchyItem("inline trait", Structure.symbolKind(traitKind), document.uri, document.range(trait), document.range(trait.start, trait.start))
                    .apply { data = itemData(targetKey(document.uri, trait.path.asJsonPointer()), traitKind) }
            }
            val target = context.references.finalTarget(document, raw) ?: return@mapNotNull null
            val property = target.node.parent as? PropertyNode
            val traitKind = RefKinds.kindsAt(target.node.path, target.document.spec).firstOrNull { it in HIERARCHY_KINDS }
                ?: (target.document.spec as? SpecKind.Component)?.type?.kind ?: ObjectKind.MESSAGE_TRAIT
            if (property != null) item(target.document, property, traitKind)
            else TypeHierarchyItem(target.document.uri.substringAfterLast('/'), Structure.symbolKind(traitKind), target.document.uri,
                target.document.range(target.node), target.document.range(target.node.start, target.node.start))
                .apply { data = itemData(targetKey(target.document.uri, target.identity.pointer), traitKind) }
        }
    }

    /** Trait → the messages/operations that apply it. */
    fun subtypes(item: TypeHierarchyItem): List<TypeHierarchyItem> {
        val (key, kind) = parseData(item) ?: return emptyList()
        if (kind != ObjectKind.MESSAGE_TRAIT && kind != ObjectKind.OPERATION_TRAIT) return emptyList()
        return context.index.referencesTo(key)
            .filter { it.holderPointer.contains("/traits/") }
            .mapNotNull { ref ->
                val document = context.document(ref.uri) ?: return@mapNotNull null
                val ownerPointer = ref.holderPointer.substringBeforeLast("/traits/")
                val owner = document.nodeAtPointer(ownerPointer) ?: return@mapNotNull null
                val property = owner.parent as? PropertyNode ?: return@mapNotNull null
                val ownerKind = if (kind == ObjectKind.MESSAGE_TRAIT) ObjectKind.MESSAGE else ObjectKind.OPERATION
                item(document, property, ownerKind)
            }
    }

    private fun item(document: ParsedDocument, property: PropertyNode, kind: ObjectKind) =
        TypeHierarchyItem(property.name, Structure.symbolKind(kind), document.uri, document.range(property), document.range(property.key)).apply {
            detail = kind.title
            data = itemData(targetKey(document.uri, property.path.asJsonPointer()), kind)
        }

    private fun itemData(key: String, kind: ObjectKind) = JsonObject().apply {
        addProperty("key", key)
        addProperty("kind", kind.name)
    }

    private fun parseData(item: TypeHierarchyItem): Pair<String, ObjectKind>? {
        val data = item.data as? JsonObject ?: return null
        val key = data.get("key")?.asString ?: return null
        val kind = runCatching { ObjectKind.valueOf(data.get("kind").asString) }.getOrNull() ?: return null
        return key to kind
    }

    companion object {
        const val SHOW_REFERENCES_COMMAND = "asyncapi.showReferences"
        private val URL_FIELDS = setOf("url", "termsOfService", "openIdConnectUrl", "authorizationUrl", "tokenUrl", "refreshUrl")
        private val HIERARCHY_KINDS = setOf(ObjectKind.MESSAGE, ObjectKind.OPERATION, ObjectKind.MESSAGE_TRAIT, ObjectKind.OPERATION_TRAIT)
    }
}

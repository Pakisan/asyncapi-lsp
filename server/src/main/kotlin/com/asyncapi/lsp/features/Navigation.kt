package com.asyncapi.lsp.features

import com.asyncapi.lsp.ServerContext
import com.asyncapi.lsp.documentpath.DocumentPath
import com.asyncapi.lsp.documentpath.PathSegment
import com.asyncapi.lsp.reference.lsp.ReferenceTarget
import com.asyncapi.lsp.semantics.Model
import com.asyncapi.lsp.semantics.RefKinds
import com.asyncapi.lsp.semantics.obj
import com.asyncapi.lsp.spec.ObjectKind
import com.asyncapi.lsp.spec.SchemaStore
import com.asyncapi.lsp.syntax.ArrayNode
import com.asyncapi.lsp.syntax.ObjectNode
import com.asyncapi.lsp.syntax.PropertyNode
import com.asyncapi.lsp.syntax.ScalarNode
import com.asyncapi.lsp.workspace.IndexedRef
import com.asyncapi.lsp.workspace.ParsedDocument
import com.asyncapi.lsp.workspace.targetKey
import org.eclipse.lsp4j.DocumentHighlight
import org.eclipse.lsp4j.DocumentHighlightKind
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.LocationLink
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range

/** Go to definition / declaration / type definition / implementation, find references, highlight. */
class Navigation(private val context: ServerContext) {

    // ---- definition & declaration ------------------------------------------------------------

    /** `$ref` → the end of its chain; `{param}` → its declaration; v2 names → what they name. */
    suspend fun definition(document: ParsedDocument, offset: Int): List<LocationLink> {
        Model.refSiteAt(document, offset)?.takeIf { it.value.contains(offset) }?.let { site ->
            val target = context.references.finalTarget(document, site.raw) ?: return emptyList()
            return listOf(link(document.range(site.value), target))
        }
        return nameDefinitions(document, offset)
    }

    /** `$ref` → only the first hop, so chains can be walked one step at a time. */
    suspend fun declaration(document: ParsedDocument, offset: Int): List<LocationLink> {
        Model.refSiteAt(document, offset)?.takeIf { it.value.contains(offset) }?.let { site ->
            val target = context.references.firstHop(document, site.raw) ?: return emptyList()
            return listOf(link(document.range(site.value), target))
        }
        return nameDefinitions(document, offset)
    }

    private fun nameDefinitions(document: ParsedDocument, offset: Int): List<LocationLink> {
        val node = document.root?.nodeAt(offset) as? ScalarNode ?: return emptyList()
        val root = document.root as? ObjectNode ?: return emptyList()

        // {param} in an address / host / pathname / url.
        if (!node.isKey) {
            val holder = (node.parent as? PropertyNode)?.parent as? ObjectNode
            val field = (node.parent as? PropertyNode)?.name
            val declarations = when (field) {
                "address" -> holder?.obj("parameters")
                "host", "pathname", "url" -> holder?.obj("variables")
                else -> null
            }
            if (declarations != null) {
                val caret = offset - node.contentStart
                val match = Regex("\\{([^{}]+)}").findAll(node.stringValue.orEmpty())
                    .firstOrNull { caret >= it.range.first && caret <= it.range.last }
                val declared = match?.let { declarations.property(it.groupValues[1]) }
                if (match != null && declared != null) {
                    val start = node.contentStart + match.range.first
                    return listOf(LocationLink(document.uri, document.range(declared), document.range(declared.key), document.range(start, start + match.value.length)))
                }
            }
        }

        if (document.spec.majorVersion == 2) {
            val path = node.path
            val segments = path.segments.map { (it as? PathSegment.Field)?.name ?: "#" }
            // channels.<c>.servers[i] -> servers.<name>
            if (!node.isKey && segments.size == 4 && segments[0] == "channels" && segments[2] == "servers") {
                root.obj("servers")?.property(node.stringValue.orEmpty())?.let {
                    return listOf(LocationLink(document.uri, document.range(it), document.range(it.key), document.range(node)))
                }
            }
            // security requirement keys -> components.securitySchemes.<name>
            if (node.isKey && segments.size >= 3 && segments[segments.size - 3] == "security") {
                root.obj("components")?.obj("securitySchemes")?.property(node.stringValue.orEmpty())?.let {
                    return listOf(LocationLink(document.uri, document.range(it), document.range(it.key), document.range(node)))
                }
            }
        }
        return emptyList()
    }

    private fun link(origin: Range, target: ReferenceTarget): LocationLink {
        val node = target.node
        val property = node.parent as? PropertyNode
        val full = target.document.range(property ?: node)
        val selection = property?.let { target.document.range(it.key) } ?: target.document.range(node.start, node.start)
        return LocationLink(target.document.uri, full, selection, origin)
    }

    // ---- type definition -----------------------------------------------------------------------

    /**
     * On a message: its payload and headers schemas. On a v3 operation: its channel and messages.
     * On any other key: the JSON Schema that defines it, opened read-only from the bundled schemas.
     */
    suspend fun typeDefinition(document: ParsedDocument, offset: Int): List<LocationLink> {
        Model.refSiteAt(document, offset)?.takeIf { it.value.contains(offset) }?.let { return definition(document, offset) }
        val node = document.root?.nodeAt(offset) ?: return emptyList()
        val property = when {
            node is ScalarNode && node.isKey -> node.parent as PropertyNode
            node is PropertyNode -> node
            else -> return emptyList()
        }
        val value = property.value as? ObjectNode
        val kinds = RefKinds.kindsAt(property.path, document.spec)
        val fields = when {
            ObjectKind.MESSAGE in kinds || ObjectKind.MESSAGE_TRAIT in kinds -> listOf("payload", "headers")
            ObjectKind.OPERATION in kinds -> listOf("channel", "messages")
            ObjectKind.CHANNEL in kinds -> listOf("messages")
            else -> emptyList()
        }
        val links = mutableListOf<LocationLink>()
        if (value != null) {
            for (field in fields) {
                val child = value.property(field)?.value ?: continue
                val holders = when (child) {
                    is ArrayNode -> child.items
                    is ObjectNode -> if (child.property("\$ref") != null) listOf(child) else if (field == "messages") child.properties.mapNotNull { it.value } else listOf(child)
                    else -> emptyList()
                }
                for (holder in holders) {
                    val raw = ((holder as? ObjectNode)?.property("\$ref")?.value as? ScalarNode)?.stringValue
                    if (raw != null) {
                        context.references.finalTarget(document, raw)?.let { links += link(document.range(property.key), it) }
                    } else {
                        links += LocationLink(document.uri, document.range(holder), document.range(holder.start, holder.start), document.range(property.key))
                    }
                }
            }
        }
        if (links.isNotEmpty()) return links

        // Fall back to the JSON Schema of the key.
        // A key whose own schema is anonymous (e.g. `info.title`) opens the schema of the object holding it.
        val facts = document.schemaFactsAt(property.path)
        val parent = property.parent?.let { (it.parent as? PropertyNode)?.path ?: if (it.parent == null) it.path else null }
        val schemaUri = facts.schemas.firstOrNull { it.node.has("title") }?.base
            ?: parent?.let { path -> document.schemaFactsAt(path).schemas.firstOrNull { it.node.has("title") }?.base }
            ?: facts.schemas.firstOrNull()?.base
            ?: return emptyList()
        val virtual = SchemaDocuments.toVirtual(schemaUri.toString()) ?: return emptyList()
        val zero = Range(Position(0, 0), Position(0, 0))
        return listOf(LocationLink(virtual, zero, zero, document.range(property.key)))
    }

    // ---- references ----------------------------------------------------------------------------

    /** The `<uri>#<pointer>` the caret designates: a `$ref`'s first hop, or the object under a key. */
    fun targetKeyAt(document: ParsedDocument, offset: Int): String? {
        Model.refSiteAt(document, offset)?.takeIf { it.value.contains(offset) }?.let { site ->
            return site.firstHop(document)?.let { targetKey(it) }
        }
        val node = document.root?.nodeAt(offset) as? ScalarNode ?: return null
        if (!node.isKey) return null
        return targetKey(document.uri, node.path.asJsonPointer())
    }

    fun references(document: ParsedDocument, offset: Int, includeDeclaration: Boolean): List<Location> {
        context.index.update(document)
        val key = targetKeyAt(document, offset) ?: return emptyList()
        val result = context.index.referencesTo(key).map { Location(it.uri, it.range) }.toMutableList()
        if (includeDeclaration) declarationLocation(key)?.let { result.add(0, it) }
        return result.distinctBy { it.uri + it.range }
    }

    /** Location of the key that declares `<uri>#<pointer>`. */
    fun declarationLocation(key: String): Location? {
        val uri = key.substringBefore('#')
        val pointer = key.substringAfter('#')
        val document = context.document(uri) ?: return null
        val node = document.nodeAtPointer(pointer) ?: return null
        val anchor = (node.parent as? PropertyNode)?.key ?: node
        return Location(document.uri, document.range(anchor.start, if (anchor is ScalarNode) anchor.end else anchor.start))
    }

    // ---- implementations -------------------------------------------------------------------------

    /**
     * Who "implements" what the caret is on: the operations bound to a channel, the operations that
     * send or receive a message, the objects that apply a trait.
     */
    fun implementations(document: ParsedDocument, offset: Int): List<Location> {
        context.index.update(document)
        val key = targetKeyAt(document, offset) ?: return emptyList()
        return context.index.referencesTo(key).mapNotNull { owner(it) }.distinctBy { it.uri + it.range }
    }

    /** The AsyncAPI object that holds a reference, e.g. the operation holding `channel: {$ref}`. */
    fun owner(ref: IndexedRef): Location? {
        val document = context.document(ref.uri) ?: return null
        var path = DocumentPath.ofJsonPointer(ref.holderPointer)
        val ownKinds = RefKinds.kindsAt(path, document.spec)
        while (!path.isRoot) {
            path = path.parent
            val kinds = RefKinds.kindsAt(path, document.spec)
            if (kinds.isNotEmpty() && kinds.intersect(ownKinds).isEmpty() && kinds.any { it in OWNER_KINDS }) {
                val node = document.root?.find(path) ?: return null
                val property = node.parent as? PropertyNode ?: return null
                return Location(document.uri, document.range(property.key))
            }
        }
        return null
    }

    // ---- highlight -----------------------------------------------------------------------------

    fun highlights(document: ParsedDocument, offset: Int): List<DocumentHighlight> {
        val node = document.root?.nodeAt(offset)

        // {param} occurrences and their declaration.
        if (node is ScalarNode && !node.isKey) {
            val targets = Signature.templateTargets(document, node)
            if (targets != null) {
                val caret = offset - node.contentStart
                val match = Regex("\\{([^{}]+)}").findAll(node.stringValue.orEmpty()).firstOrNull { caret >= it.range.first && caret <= it.range.last }
                if (match != null) {
                    val name = match.groupValues[1]
                    val result = mutableListOf<DocumentHighlight>()
                    Regex("\\{" + Regex.escape(name) + "}").findAll(node.stringValue.orEmpty()).forEach {
                        val start = node.contentStart + it.range.first
                        result += DocumentHighlight(document.range(start, start + it.value.length), DocumentHighlightKind.Read)
                    }
                    val holder = (node.parent as? PropertyNode)?.parent as? ObjectNode
                    (holder?.obj("parameters") ?: holder?.obj("variables"))?.property(name)?.let {
                        result += DocumentHighlight(document.range(it.key), DocumentHighlightKind.Write)
                    }
                    return result
                }
            }
        }

        val key = targetKeyAt(document, offset) ?: return emptyList()
        val result = mutableListOf<DocumentHighlight>()
        Model.refSites(document).forEach { site ->
            val hop = site.firstHop(document) ?: return@forEach
            if (targetKey(hop) == key) result += DocumentHighlight(document.range(site.value), DocumentHighlightKind.Read)
        }
        if (key.substringBefore('#') == document.key) {
            document.nodeAtPointer(key.substringAfter('#'))?.let { target ->
                (target.parent as? PropertyNode)?.let { result += DocumentHighlight(document.range(it.key), DocumentHighlightKind.Write) }
            }
        }
        return result
    }

    private companion object {
        val OWNER_KINDS = setOf(ObjectKind.OPERATION, ObjectKind.MESSAGE, ObjectKind.CHANNEL, ObjectKind.SERVER, ObjectKind.OPERATION_REPLY)
    }
}

/** Bundled JSON Schemas, served read-only to clients under `asyncapi-schema:`. */
object SchemaDocuments {
    const val SCHEME = "asyncapi-schema"

    fun toVirtual(schemaUri: String): String? =
        if (schemaUri.startsWith(SchemaStore.ID_PREFIX)) "$SCHEME:/" + schemaUri.removePrefix(SchemaStore.ID_PREFIX) else null

    fun text(virtual: String): String? {
        if (!virtual.startsWith("$SCHEME:")) return null
        val path = virtual.removePrefix("$SCHEME:").trimStart('/')
        val document = SchemaStore.document(SchemaStore.ID_PREFIX + path) ?: return null
        return Texts.write(document, com.asyncapi.lsp.reference.format.DocumentFormat.JSON)
    }
}

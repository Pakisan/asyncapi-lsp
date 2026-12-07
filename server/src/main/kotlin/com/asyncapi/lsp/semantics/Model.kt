package com.asyncapi.lsp.semantics

import com.asyncapi.lsp.documentpath.DocumentPath
import com.asyncapi.lsp.documentpath.PathSegment
import com.asyncapi.lsp.reference.JsonReferences
import com.asyncapi.lsp.reference.ReferenceIdentity
import com.asyncapi.lsp.reference.ReferenceUri
import com.asyncapi.lsp.spec.ObjectKind
import com.asyncapi.lsp.syntax.ObjectNode
import com.asyncapi.lsp.syntax.PropertyNode
import com.asyncapi.lsp.syntax.ScalarNode
import com.asyncapi.lsp.syntax.SyntaxNode
import com.asyncapi.lsp.workspace.ParsedDocument
import com.asyncapi.lsp.workspace.Uris

/** One `"$ref": "<value>"` written in a document. */
data class RefSite(
    /** The `$ref` property. */
    val property: PropertyNode,
    /** Its string value. */
    val value: ScalarNode,
    /** Path of the object holding the `$ref`. */
    val holderPath: DocumentPath,
) {
    val raw: String get() = value.stringValue.orEmpty()

    /** Where the reference points before any chain is followed; `null` when it is malformed. */
    fun firstHop(baseDocument: ParsedDocument): ReferenceIdentity? = runCatching {
        val reference = ReferenceUri.parse(raw)
        val identity = ReferenceIdentity.of(baseDocument.javaUri, reference)
        identity.copy(documentUri = Uris.toUri(Uris.key(identity.documentUri)))
    }.getOrNull()
}

/** A named AsyncAPI object defined in a document: a server, a channel, a component, … */
data class Definition(
    val name: String,
    val kind: ObjectKind,
    val property: PropertyNode,
    val path: DocumentPath,
) {
    val pointer: String get() = path.asJsonPointer()
}

/** Read-only queries over one parsed document. */
object Model {

    fun refSites(document: ParsedDocument): List<RefSite> {
        val root = document.root ?: return emptyList()
        val result = mutableListOf<RefSite>()
        root.walk { node ->
            if (node is PropertyNode && node.name == JsonReferences.FIELD && node.parent is ObjectNode) {
                val value = node.value as? ScalarNode ?: return@walk
                if (value.value is String) result += RefSite(node, value, node.parent!!.path)
            }
        }
        return result
    }

    fun refSiteAt(document: ParsedDocument, offset: Int): RefSite? {
        val node = document.root?.nodeAt(offset) ?: return null
        val property = when {
            node is ScalarNode && node.parent is PropertyNode -> node.parent as PropertyNode
            node is PropertyNode -> node
            else -> return null
        }
        if (property.name != JsonReferences.FIELD) return null
        val value = property.value as? ScalarNode ?: return null
        if (value.value !is String) return null
        return RefSite(property, value, property.parent?.path ?: DocumentPath.ROOT)
    }

    /**
     * Named objects: every property whose value sits where an AsyncAPI object of some kind may
     * stand (a server, a component message, …) and is not itself only a `$ref`.
     */
    fun definitions(document: ParsedDocument, includeReferences: Boolean = false): List<Definition> {
        val root = document.root as? ObjectNode ?: return emptyList()
        if (!document.isSpec) return emptyList()
        val result = mutableListOf<Definition>()
        fun visit(node: SyntaxNode, depth: Int) {
            if (depth > 8) return
            val obj = node.resolveAlias() as? ObjectNode ?: return
            for (property in obj.properties) {
                val value = property.value?.resolveAlias() ?: continue
                val path = property.path
                val kinds = RefKinds.kindsAt(path, document.spec)
                if (kinds.isNotEmpty() && value is ObjectNode) {
                    val isReference = value.property(JsonReferences.FIELD) != null
                    if (includeReferences || !isReference) {
                        result += Definition(property.name, kinds.first(), property, path)
                    }
                }
                if (value is ObjectNode) visit(value, depth + 1)
                if (value is com.asyncapi.lsp.syntax.ArrayNode) value.items.forEach { visit(it, depth + 1) }
            }
        }
        visit(root, 0)
        return result
    }

    /** The definition whose key or value span contains [offset], innermost first. */
    fun definitionAt(document: ParsedDocument, offset: Int): Definition? =
        definitions(document).filter { it.property.key.contains(offset) }.minByOrNull { it.property.end - it.property.start }

    fun lastField(path: DocumentPath): String? = (path.lastSegment as? PathSegment.Field)?.name
}

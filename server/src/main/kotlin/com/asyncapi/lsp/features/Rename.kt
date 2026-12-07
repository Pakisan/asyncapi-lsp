package com.asyncapi.lsp.features

import com.asyncapi.lsp.ServerContext
import com.asyncapi.lsp.documentpath.DocumentPath
import com.asyncapi.lsp.documentpath.PathSegment
import com.asyncapi.lsp.reference.ReferenceKind
import com.asyncapi.lsp.reference.ReferenceUri
import com.asyncapi.lsp.semantics.Model
import com.asyncapi.lsp.semantics.RefKinds
import com.asyncapi.lsp.syntax.ObjectNode
import com.asyncapi.lsp.syntax.PropertyNode
import com.asyncapi.lsp.syntax.ScalarNode
import com.asyncapi.lsp.workspace.ParsedDocument
import com.asyncapi.lsp.workspace.Uris
import com.asyncapi.lsp.workspace.targetKey
import org.eclipse.lsp4j.FileRename
import org.eclipse.lsp4j.PrepareRenameResult
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import java.nio.file.Path

/**
 * Renames a named object (server, channel, operation, message, component, parameter, variable…)
 * and rewrites every `$ref` that points at it or into it, across the workspace. Also keeps
 * relative `$ref` paths working when files are renamed or moved.
 */
class Rename(private val context: ServerContext) {

    private data class Target(val document: ParsedDocument, val property: PropertyNode)

    fun prepare(document: ParsedDocument, offset: Int): PrepareRenameResult? {
        val target = targetAt(document, offset) ?: return null
        val key = target.property.key
        val range = if (target.document.key == document.key && key.contains(offset)) {
            document.range(key.contentStart, key.contentEnd)
        } else {
            val site = Model.refSiteAt(document, offset) ?: return null
            val raw = site.raw
            val segmentStart = raw.lastIndexOf('/') + 1
            // Only the last pointer segment is renamed through a reference.
            if (site.value.raw.length - (if (site.value.quoted) 2 else 0) != raw.length) return null
            document.range(site.value.contentStart + segmentStart, site.value.contentEnd)
        }
        return PrepareRenameResult(range, target.property.name)
    }

    fun rename(document: ParsedDocument, offset: Int, newName: String): WorkspaceEdit {
        val target = targetAt(document, offset)
            ?: throw ResponseErrorException(ResponseError(ResponseErrorCode.InvalidRequest, "Nothing to rename here", null))
        if (newName.isEmpty()) throw ResponseErrorException(ResponseError(ResponseErrorCode.InvalidParams, "The name must not be empty", null))
        val owner = target.property.parent as? ObjectNode
        if (owner?.property(newName) != null) {
            throw ResponseErrorException(ResponseError(ResponseErrorCode.InvalidParams, "'$newName' already exists here", null))
        }
        val edits = LinkedHashMap<String, MutableList<TextEdit>>()
        fun add(uri: String, edit: TextEdit) {
            val list = edits.getOrPut(uri) { mutableListOf() }
            if (list.none { it.range == edit.range }) list += edit
        }

        val targetDocument = target.document
        add(targetDocument.uri, Edits.renameKey(targetDocument, target.property.key, newName))

        // Every $ref into the renamed object, workspace-wide.
        context.store.openDocuments().forEach { context.index.update(it) }
        val oldPath = target.property.path
        val newPath = DocumentPath(oldPath.segments.dropLast(1) + PathSegment.Field(newName))
        val oldKey = targetKey(targetDocument.uri, oldPath.asJsonPointer())
        for (ref in context.index.referencesInto(oldKey)) {
            val referencing = context.document(ref.uri) ?: continue
            val site = Model.refSites(referencing).firstOrNull { referencing.range(it.value) == ref.range } ?: continue
            val raw = site.raw
            val hash = raw.indexOf('#')
            if (hash < 0) continue
            val fragment = raw.substring(hash + 1)
            val oldPointer = oldPath.asJsonPointer()
            if (fragment != oldPointer && !fragment.startsWith("$oldPointer/")) continue
            val rewritten = raw.substring(0, hash + 1) + newPath.asJsonPointer() + fragment.removePrefix(oldPointer)
            add(referencing.uri, Edits.replaceString(referencing, site.value, rewritten))
        }

        // {name} in a channel address / server host when a parameter or variable is renamed.
        val holder = owner?.parent as? PropertyNode
        val holderObject = holder?.parent as? ObjectNode
        val templateFields = when (holder?.name) {
            "parameters" -> listOf("address")
            "variables" -> listOf("host", "pathname", "url")
            else -> emptyList()
        }
        for (field in templateFields) {
            val scalar = holderObject?.property(field)?.value as? ScalarNode ?: continue
            val text = scalar.stringValue ?: continue
            if (scalar.raw.length - (if (scalar.quoted) 2 else 0) != text.length) continue
            val token = "{${target.property.name}}"
            var index = text.indexOf(token)
            while (index >= 0) {
                val start = scalar.contentStart + index
                add(targetDocument.uri, TextEdit(targetDocument.range(start, start + token.length), "{$newName}"))
                index = text.indexOf(token, index + token.length)
            }
        }
        return WorkspaceEdit(edits.mapValues { it.value.toList() })
    }

    /** The named object under the caret: its key, or the last segment of a `$ref` that names it. */
    private fun targetAt(document: ParsedDocument, offset: Int): Target? {
        val node = document.root?.nodeAt(offset)
        if (node is ScalarNode && node.isKey) {
            val property = node.parent as PropertyNode
            if (renamable(document, property)) return Target(document, property)
            return null
        }
        val site = Model.refSiteAt(document, offset) ?: return null
        val hop = site.firstHop(document) ?: return null
        val targetDocument = context.document(hop.documentUri.toString()) ?: return null
        val targetNode = targetDocument.nodeAtPointer(hop.pointer) ?: return null
        val property = targetNode.parent as? PropertyNode ?: return null
        return if (renamable(targetDocument, property)) Target(targetDocument, property) else null
    }

    private fun renamable(document: ParsedDocument, property: PropertyNode): Boolean {
        if (property.name.startsWith("\$")) return false
        val path = property.path
        if (RefKinds.kindsAt(path, document.spec).isNotEmpty()) return true
        // Any entry of a components section is a name the author chose.
        val segments = path.segments
        return segments.size == 3 && (segments[0] as? PathSegment.Field)?.name == "components"
    }

    // ---- file renames --------------------------------------------------------------------------

    /** `workspace/willRenameFiles`: rewrites relative `$ref` paths affected by moving files. */
    fun willRenameFiles(renames: List<FileRename>): WorkspaceEdit? {
        val moves = renames.mapNotNull { rename ->
            val from = Uris.pathOf(rename.oldUri) ?: return@mapNotNull null
            val to = Uris.pathOf(rename.newUri) ?: return@mapNotNull null
            from to to
        }
        if (moves.isEmpty()) return null
        context.store.openDocuments().forEach { context.index.update(it) }
        fun moved(path: Path): Path? = moves.firstNotNullOfOrNull { (from, to) ->
            when {
                path == from -> to
                path.startsWith(from) -> to.resolve(from.relativize(path))
                else -> null
            }
        }

        val edits = LinkedHashMap<String, MutableList<TextEdit>>()
        for (file in context.index.all()) {
            val document = context.document(file.uri) ?: continue
            val sourcePath = Uris.pathOf(document.uri) ?: continue
            val newSourcePath = moved(sourcePath) ?: sourcePath
            for (site in Model.refSites(document)) {
                val reference = runCatching { ReferenceUri.parse(site.raw) }.getOrNull() ?: continue
                if (reference.kind != ReferenceKind.FILE) continue
                val location = reference.location ?: continue
                if (location.startsWith("/") || location.contains("://")) continue
                val targetPath = runCatching { sourcePath.resolveSibling(location).normalize() }.getOrNull() ?: continue
                val newTargetPath = moved(targetPath) ?: targetPath
                if (newTargetPath == targetPath && newSourcePath == sourcePath) continue
                var relative = newSourcePath.parent.relativize(newTargetPath).toString().replace('\\', '/')
                if (!relative.startsWith(".")) relative = "./$relative"
                if (location.startsWith("./") == false && !location.startsWith("../")) relative = relative.removePrefix("./")
                val rewritten = relative + (site.raw.substringAfter('#', "").let { if (site.raw.contains('#')) "#$it" else "" })
                if (rewritten != site.raw) {
                    edits.getOrPut(document.uri) { mutableListOf() } += Edits.replaceString(document, site.value, rewritten)
                }
            }
        }
        return if (edits.isEmpty()) null else WorkspaceEdit(edits.mapValues { it.value.toList() })
    }

}

package com.asyncapi.lsp.features

import com.asyncapi.lsp.ServerContext
import com.asyncapi.lsp.reference.format.DocumentFormat
import com.asyncapi.lsp.semantics.RefKinds
import com.asyncapi.lsp.spec.ObjectKind
import com.asyncapi.lsp.syntax.AliasNode
import com.asyncapi.lsp.syntax.ArrayNode
import com.asyncapi.lsp.syntax.ObjectNode
import com.asyncapi.lsp.syntax.PropertyNode
import com.asyncapi.lsp.syntax.ScalarKind
import com.asyncapi.lsp.syntax.ScalarNode
import com.asyncapi.lsp.syntax.SyntaxNode
import com.asyncapi.lsp.workspace.ParsedDocument
import org.eclipse.lsp4j.DocumentSymbol
import org.eclipse.lsp4j.FoldingRange
import org.eclipse.lsp4j.FoldingRangeKind
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.SelectionRange
import org.eclipse.lsp4j.SymbolKind
import org.eclipse.lsp4j.WorkspaceSymbol
import org.eclipse.lsp4j.jsonrpc.messages.Either

/** Document outline, workspace symbols, folding and smart selection: all straight off the tree. */
class Structure(private val context: ServerContext) {

    // ---- symbols -------------------------------------------------------------------------------

    fun documentSymbols(document: ParsedDocument): List<DocumentSymbol> {
        val root = document.root?.resolveAlias() as? ObjectNode ?: return emptyList()
        return root.properties.mapNotNull { symbol(document, it, 0) }
    }

    private fun symbol(document: ParsedDocument, property: PropertyNode, depth: Int): DocumentSymbol? {
        if (property.name.isEmpty()) return null
        val value = property.value?.resolveAlias()
        val kinds = if (document.isSpec) RefKinds.kindsAt(property.path, document.spec) else emptySet()
        val asyncKind = kinds.firstOrNull()
        val symbolKind = asyncKind?.let { symbolKind(it) } ?: when (value) {
            is ObjectNode -> if (depth == 0 && document.isSpec) SymbolKind.Module else SymbolKind.Object
            is ArrayNode -> SymbolKind.Array
            is ScalarNode -> when (value.kind) {
                ScalarKind.STRING -> if (property.name == "\$ref") SymbolKind.Key else SymbolKind.String
                ScalarKind.NUMBER -> SymbolKind.Number
                ScalarKind.BOOLEAN -> SymbolKind.Boolean
                ScalarKind.NULL -> SymbolKind.Null
            }
            else -> SymbolKind.Field
        }
        val detail = when {
            asyncKind != null && value is ObjectNode && value.property("\$ref") != null ->
                "${asyncKind.title} → ${(value.property("\$ref")?.value as? ScalarNode)?.stringValue}"
            asyncKind != null -> asyncKind.title
            value is ScalarNode -> value.value?.toString()?.let { if (it.length > 60) it.take(57) + "…" else it }
            value is ArrayNode -> "${value.items.size} items"
            else -> null
        }
        val children = if (depth < MAX_DEPTH) when (value) {
            is ObjectNode -> value.properties.mapNotNull { symbol(document, it, depth + 1) }
            is ArrayNode -> value.items.mapIndexedNotNull { index, item ->
                val obj = item.resolveAlias() as? ObjectNode ?: return@mapIndexedNotNull null
                val name = (obj.property("name")?.value as? ScalarNode)?.stringValue
                    ?: (obj.property("\$ref")?.value as? ScalarNode)?.stringValue
                    ?: "[$index]"
                DocumentSymbol(name, SymbolKind.Object, document.range(item), document.range(item.start, item.start),
                    null, obj.properties.mapNotNull { symbol(document, it, depth + 2) })
            }
            else -> emptyList()
        } else emptyList()
        return DocumentSymbol(property.name, symbolKind, document.range(property), document.range(property.key), detail, children)
    }

    fun workspaceSymbols(query: String): List<WorkspaceSymbol> {
        // Open documents may be newer than the index.
        context.store.openDocuments().forEach { context.index.update(it) }
        return context.index.definitions()
            .filter { matches(query, it.name) }
            .take(MAX_WORKSPACE_SYMBOLS)
            .map { definition ->
                WorkspaceSymbol(
                    definition.name,
                    symbolKind(definition.kind),
                    Either.forLeft(Location(definition.uri, definition.selectionRange)),
                    definition.kind.title,
                )
            }.toList()
    }

    /** Case-insensitive subsequence match, as editors do for symbol search. */
    private fun matches(query: String, name: String): Boolean {
        if (query.isEmpty()) return true
        var i = 0
        for (c in name) if (i < query.length && c.equals(query[i], ignoreCase = true)) i++
        return i == query.length
    }

    // ---- folding -------------------------------------------------------------------------------

    fun foldingRanges(document: ParsedDocument): List<FoldingRange> {
        val result = mutableListOf<FoldingRange>()
        val root = document.root
        root?.walk { node ->
            val container = node is ObjectNode || node is ArrayNode
            if (!container) {
                // Multi-line scalars (YAML block scalars, long quoted strings).
                if (node is ScalarNode && !node.isKey) fold(document, node.parent as? PropertyNode ?: node, node, null, result)
                return@walk
            }
            val owner = node.parent as? PropertyNode
            val count = when (node) {
                is ObjectNode -> node.properties.size
                is ArrayNode -> node.items.size
                else -> 0
            }
            val collapsed = when (node) {
                is ObjectNode -> "{$count}"
                else -> "[$count]"
            }
            fold(document, owner ?: node, node, (owner?.name?.let { "$it " } ?: "") + collapsed, result)
        }
        if (document.format == DocumentFormat.YAML) result += commentBlocks(document)
        return result.distinctBy { it.startLine }
    }

    private fun fold(document: ParsedDocument, from: SyntaxNode, to: SyntaxNode, collapsed: String?, result: MutableList<FoldingRange>) {
        if (to is AliasNode) return
        val startLine = document.lines.lineOf(from.start)
        var endLine = document.lines.lineOf(to.end)
        // JSON: keep the closing bracket visible.
        if (document.format == DocumentFormat.JSON && (to is ObjectNode || to is ArrayNode)) endLine--
        if (endLine <= startLine) return
        result += FoldingRange(startLine, endLine).apply {
            kind = FoldingRangeKind.Region
            if (collapsed != null) collapsedText = collapsed
        }
    }

    private fun commentBlocks(document: ParsedDocument): List<FoldingRange> {
        val result = mutableListOf<FoldingRange>()
        var start = -1
        for (line in 0 until document.lines.lineCount) {
            val isComment = document.lines.lineText(line).trimStart().startsWith("#")
            if (isComment && start < 0) start = line
            if (!isComment && start >= 0) {
                if (line - 1 > start) result += FoldingRange(start, line - 1).apply { kind = FoldingRangeKind.Comment }
                start = -1
            }
        }
        if (start >= 0 && document.lines.lineCount - 1 > start) {
            result += FoldingRange(start, document.lines.lineCount - 1).apply { kind = FoldingRangeKind.Comment }
        }
        return result
    }

    // ---- selection ranges ------------------------------------------------------------------------

    fun selectionRanges(document: ParsedDocument, offsets: List<Int>): List<SelectionRange> = offsets.map { offset ->
        val chain = mutableListOf<SyntaxNode>()
        var node: SyntaxNode? = document.root?.nodeAt(offset)
        while (node != null) {
            chain += node
            node = node.parent
        }
        var result: SelectionRange? = null
        // Outermost first, each one the parent of the next.
        for (n in chain.asReversed()) {
            val range = document.range(n)
            if (result?.range == range) continue
            result = SelectionRange(range, result)
        }
        result ?: SelectionRange(document.range(offset, offset), null)
    }

    companion object {
        private const val MAX_DEPTH = 12
        private const val MAX_WORKSPACE_SYMBOLS = 500

        fun symbolKind(kind: ObjectKind): SymbolKind = when (kind) {
            ObjectKind.SERVER -> SymbolKind.Struct
            ObjectKind.SERVER_VARIABLE -> SymbolKind.Variable
            ObjectKind.CHANNEL -> SymbolKind.Event
            ObjectKind.PARAMETER -> SymbolKind.TypeParameter
            ObjectKind.OPERATION -> SymbolKind.Method
            ObjectKind.OPERATION_REPLY -> SymbolKind.Function
            ObjectKind.MESSAGE -> SymbolKind.Object
            ObjectKind.SCHEMA -> SymbolKind.Class
            ObjectKind.MESSAGE_TRAIT, ObjectKind.OPERATION_TRAIT -> SymbolKind.Interface
            ObjectKind.SECURITY_SCHEME -> SymbolKind.Key
            ObjectKind.TAG -> SymbolKind.EnumMember
            ObjectKind.CORRELATION_ID -> SymbolKind.Constant
            ObjectKind.SERVER_BINDINGS, ObjectKind.CHANNEL_BINDINGS, ObjectKind.OPERATION_BINDINGS, ObjectKind.MESSAGE_BINDINGS -> SymbolKind.Package
            else -> SymbolKind.Object
        }
    }
}

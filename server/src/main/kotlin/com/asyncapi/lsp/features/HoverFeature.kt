package com.asyncapi.lsp.features

import com.asyncapi.lsp.ServerContext
import com.asyncapi.lsp.reference.ReferenceResolution
import com.asyncapi.lsp.reference.format.DocumentFormat
import com.asyncapi.lsp.reference.lsp.RemoteUris
import com.asyncapi.lsp.semantics.Model
import com.asyncapi.lsp.semantics.RefKinds
import com.asyncapi.lsp.spec.SchemaStore
import com.asyncapi.lsp.spec.SpecKind
import com.asyncapi.lsp.syntax.PropertyNode
import com.asyncapi.lsp.syntax.ScalarNode
import com.asyncapi.lsp.workspace.ParsedDocument
import com.asyncapi.lsp.documentpath.DocumentPath
import org.eclipse.lsp4j.Hover

/**
 * Hover: schema documentation for keys and values; a reference preview for `$ref` values; the
 * declaration of a `{parameter}` inside an address or host.
 */
class HoverFeature(private val context: ServerContext) {

    suspend fun hover(document: ParsedDocument, offset: Int): Hover? {
        val node = document.root?.nodeAt(offset) ?: return null

        Model.refSiteAt(document, offset)?.let { site ->
            if (site.value.contains(offset)) return referencePreview(document, site.raw, site.holderPath)?.let {
                Hover(Texts.markdown(it), document.range(site.value))
            }
        }

        if (node is ScalarNode && !node.isKey) {
            templateHover(document, node, offset)?.let { return it }
        }

        val property = when {
            node is ScalarNode && node.parent is PropertyNode -> node.parent as PropertyNode
            node is PropertyNode -> node
            else -> return null
        }
        if (document.spec == SpecKind.None) return null
        val facts = document.schemaFactsAt(property.path)
        if (facts.schemas.isEmpty()) return null
        val parentFacts = document.schemaFactsAt(property.parent?.path ?: DocumentPath.ROOT)
        val markdown = buildString {
            append("**").append(property.name).append("**")
            val types = facts.types
            if (types.isNotEmpty()) append(" `").append(types.joinToString(" | ")).append('`')
            if (property.name in parentFacts.required) append(" · _required_")
            if (facts.deprecated) append(" · _deprecated_")
            append("\n\n")
            facts.description?.let { append(it).append("\n\n") }
            val title = facts.objectTitle
            if (title != null) {
                append("_").append(title.removePrefix("AsyncAPI ")).append("_")
                val version = (document.spec as? SpecKind.Document)?.version ?: (document.spec as? SpecKind.Component)?.version
                SchemaStore.specLink(version, title)?.let { append(" — [specification](").append(it).append(")") }
                append("\n\n")
            }
            val allowed = facts.values.filter { it.isValueNode }.take(12)
            if (allowed.isNotEmpty()) append("Values: ").append(allowed.joinToString { "`${if (it.isTextual) it.asText() else it.toString()}`" })
        }.trim()
        if (markdown.isBlank()) return null
        val anchor = if (node is ScalarNode) node else property.key
        return Hover(Texts.markdown(markdown), document.range(anchor))
    }

    private fun templateHover(document: ParsedDocument, scalar: ScalarNode, offset: Int): Hover? {
        val targets = Signature.templateTargets(document, scalar) ?: return null
        val text = scalar.stringValue ?: return null
        val caret = offset - scalar.contentStart
        val match = Regex("\\{([^{}]+)}").findAll(text).firstOrNull { caret >= it.range.first && caret <= it.range.last } ?: return null
        val name = match.groupValues[1]
        val description = targets.firstOrNull { it.first == name }?.second
        val markdown = if (targets.none { it.first == name }) "`$name` is not declared" else "**$name**" + (description?.let { "\n\n$it" } ?: "")
        val start = scalar.contentStart + match.range.first
        return Hover(Texts.markdown(markdown), document.range(start, start + match.value.length))
    }

    /** Markdown preview of what a reference resolves to. */
    suspend fun referencePreview(document: ParsedDocument, raw: String, holder: DocumentPath): String? {
        val resolution = context.references.resolve(document, raw)
        return when (resolution) {
            is ReferenceResolution.Resolved -> buildString {
                val target = resolution.target
                val targetDocument = target?.let { context.references.documentAt(it.documentUri) }
                val kinds = target?.let {
                    RefKinds.kindsAt(DocumentPath.ofJsonPointer(it.pointer), targetDocument?.spec?.takeIf { s -> s != SpecKind.None } ?: document.spec)
                }.orEmpty()
                val expected = RefKinds.expectedAt(holder, document.spec)
                val kindTitle = kinds.firstOrNull()?.title ?: expected?.title
                if (kindTitle != null) append("**").append(kindTitle).append("** ")
                val name = target?.pointer?.substringAfterLast('/')?.takeIf { it.isNotEmpty() }
                if (name != null) append('`').append(name.replace("~1", "/").replace("~0", "~")).append("` ")
                if (target != null) {
                    val shown = RemoteUris.forClient(target.documentUri)
                    val sameDocument = targetDocument?.key == document.key
                    append("— ").append(if (sameDocument) "this document" else shown.substringAfterLast('/'))
                    if (resolution.hops.size > 1) append(" (via ${resolution.hops.size - 1} more reference${if (resolution.hops.size > 2) "s" else ""})")
                }
                append("\n\n")
                val format = if (resolution.content.format == DocumentFormat.UNKNOWN) document.format else resolution.content.format
                val text = resolution.content.tree?.let { Texts.write(it, if (format == DocumentFormat.YAML) DocumentFormat.YAML else DocumentFormat.JSON) }
                    ?: resolution.content.text
                append("```").append(Texts.fence(format)).append('\n')
                append(Texts.truncate(text, MAX_PREVIEW_LINES)).append("\n```")
            }
            is ReferenceResolution.Failed -> "⚠ " + resolution.error.presentableMessage
            is ReferenceResolution.AwaitingAccessDecision ->
                "Remote host `${resolution.host}` is not allowed yet. Use the quick fix to allow it, or add it to `asyncapi.references.remote.allowedHosts`."
            else -> null
        }
    }

    private companion object {
        const val MAX_PREVIEW_LINES = 40
    }
}

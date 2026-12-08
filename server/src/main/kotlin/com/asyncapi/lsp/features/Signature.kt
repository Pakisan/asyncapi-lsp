package com.asyncapi.lsp.features

import com.asyncapi.lsp.semantics.obj
import com.asyncapi.lsp.semantics.scalar
import com.asyncapi.lsp.syntax.ObjectNode
import com.asyncapi.lsp.syntax.PropertyNode
import com.asyncapi.lsp.syntax.ScalarNode
import com.asyncapi.lsp.workspace.ParsedDocument
import org.eclipse.lsp4j.ParameterInformation
import org.eclipse.lsp4j.SignatureHelp
import org.eclipse.lsp4j.SignatureInformation
import org.eclipse.lsp4j.jsonrpc.messages.Either

/**
 * Signature help for templated strings: a channel `address` takes parameters, a server `host`,
 * `pathname` (v3) or `url` (v2) takes variables. With the caret inside `{…}`, the client shows the
 * whole template as a signature and the variable under the caret as the active parameter.
 */
object Signature {

    private val TEMPLATE = Regex("\\{([^{}]*)}?")

    fun help(document: ParsedDocument, offset: Int): SignatureHelp? {
        val scalar = document.root?.nodeAt(offset) as? ScalarNode ?: return null
        if (scalar.isKey || offset < scalar.contentStart || offset > scalar.contentEnd) return null
        val targets = templateTargets(document, scalar) ?: return null
        val text = scalar.stringValue ?: return null
        val caret = offset - scalar.contentStart
        val matches = TEMPLATE.findAll(text).toList()
        val active = matches.indexOfFirst { caret > it.range.first && caret <= it.range.last + 1 }
        if (active < 0) return null
        val known = targets.toMap()
        val parameters = matches.map { match ->
            val name = match.groupValues[1]
            ParameterInformation(match.value).apply {
                val description = known[name] ?: if (name.isBlank()) null else "_'$name' is not declared_"
                description?.let { documentation = Either.forRight(Texts.markdown(it)) }
            }
        }
        val signature = SignatureInformation(text).apply {
            this.parameters = parameters
            documentation = Either.forRight(Texts.markdown(if (isServer(scalar)) "Server variables: ${targets.joinToString { it.first }}" else "Channel parameters: ${targets.joinToString { it.first }}"))
            activeParameter = active
        }
        return SignatureHelp(listOf(signature), 0, active)
    }

    private fun isServer(scalar: ScalarNode): Boolean = (scalar.parent as? PropertyNode)?.name in setOf("host", "pathname", "url")

    /**
     * Names (with descriptions) that `{…}` may hold in [scalar], or `null` when [scalar] is not a
     * templated field.
     */
    fun templateTargets(document: ParsedDocument, scalar: ScalarNode): List<Pair<String, String?>>? {
        val property = scalar.parent as? PropertyNode ?: return null
        val holder = property.parent as? ObjectNode ?: return null
        val declarations = when (property.name) {
            "address" -> holder.obj("parameters")
            "host", "pathname", "url" -> holder.obj("variables")
            else -> return null
        }
        if (property.name == "address" && document.spec.majorVersion < 3) return null
        return declarations?.properties?.map { it.name to describe(it) }.orEmpty()
    }

    private fun describe(declaration: PropertyNode): String? {
        val obj = declaration.value as? ObjectNode ?: return null
        val parts = mutableListOf<String>()
        obj.scalar("description")?.stringValue?.let { parts += it }
        (obj.property("enum")?.value as? com.asyncapi.lsp.syntax.ArrayNode)?.items?.mapNotNull { (it as? ScalarNode)?.value?.toString() }
            ?.takeIf { it.isNotEmpty() }?.let { parts += "Allowed: " + it.joinToString { v -> "`$v`" } }
        obj.scalar("default")?.value?.let { parts += "Default: `$it`" }
        obj.scalar("\$ref")?.stringValue?.let { parts += "Defined by `$it`" }
        return parts.joinToString("\n\n").ifEmpty { null }
    }
}

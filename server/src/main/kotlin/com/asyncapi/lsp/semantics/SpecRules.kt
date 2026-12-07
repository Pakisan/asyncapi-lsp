package com.asyncapi.lsp.semantics

import com.asyncapi.lsp.syntax.ArrayNode
import com.asyncapi.lsp.syntax.ObjectNode
import com.asyncapi.lsp.syntax.PropertyNode
import com.asyncapi.lsp.syntax.ScalarNode
import com.asyncapi.lsp.syntax.SyntaxNode
import com.asyncapi.lsp.spec.SpecKind
import com.asyncapi.lsp.workspace.ParsedDocument

/** A finding of a semantic rule, before it is turned into an LSP diagnostic. */
data class RuleFinding(
    val node: SyntaxNode,
    val message: String,
    val code: String,
    val warning: Boolean = false,
    /** Sub-range inside a scalar's text: [start, end) relative to the document. */
    val start: Int = node.start,
    val end: Int = node.end,
)

/**
 * Rules that JSON Schema cannot express, from the "Custom Validation Needs" section of
 * asyncapi/spec-json-schemas, plus the v3 rules on where `operation.channel` and
 * `operation.messages` must point.
 */
object SpecRules {

    private val TEMPLATE = Regex("\\{([^{}]+)}")

    fun check(document: ParsedDocument): List<RuleFinding> {
        val root = document.root ?: return emptyList()
        val findings = mutableListOf<RuleFinding>()
        duplicateKeys(root, findings)
        val spec = document.spec
        val obj = root as? ObjectNode ?: return findings
        if (spec is SpecKind.Document && spec.supported) {
            if (spec.major >= 3) v3(obj, findings) else v2(obj, findings)
            duplicateTags(obj, findings)
            keyNames(obj, findings)
        }
        return findings
    }

    private fun duplicateKeys(root: SyntaxNode, findings: MutableList<RuleFinding>) {
        root.walk { node ->
            if (node is ObjectNode) {
                node.properties.groupBy { it.name }.values.filter { it.size > 1 }.forEach { duplicates ->
                    duplicates.forEach {
                        findings += RuleFinding(it.key, "Duplicate key '${it.name}'", "duplicate-key", warning = true)
                    }
                }
            }
        }
    }

    // v3 -----------------------------------------------------------------------------------------

    private fun v3(root: ObjectNode, findings: MutableList<RuleFinding>) {
        val servers = root.obj("servers")
        servers?.properties?.forEach { server ->
            val serverObj = server.value as? ObjectNode ?: return@forEach
            val variables = serverObj.obj("variables")?.properties?.map { it.name }?.toSet().orEmpty()
            for (field in listOf("host", "pathname")) {
                templates(serverObj.scalar(field)).forEach { (name, start, end, scalar) ->
                    if (name !in variables && serverObj.property("\$ref") == null) {
                        findings += RuleFinding(scalar, "Server variable '$name' is not defined in 'variables'", "undefined-server-variable", warning = true, start = start, end = end)
                    }
                }
            }
        }
        val channels = root.obj("channels")
        channels?.properties?.forEach { channel ->
            val channelObj = channel.value as? ObjectNode ?: return@forEach
            val parameters = channelObj.obj("parameters")?.properties?.map { it.name }?.toSet().orEmpty()
            templates(channelObj.scalar("address")).forEach { (name, start, end, scalar) ->
                if (name !in parameters) {
                    findings += RuleFinding(scalar, "Channel parameter '$name' is not defined in 'parameters'", "undefined-channel-parameter", warning = true, start = start, end = end)
                }
            }
            (channelObj.property("servers")?.value as? ArrayNode)?.items?.forEach { item ->
                val ref = (item as? ObjectNode)?.scalar("\$ref") ?: return@forEach
                val raw = ref.stringValue ?: return@forEach
                if (raw.startsWith("#") && !raw.startsWith("#/servers/")) {
                    findings += RuleFinding(ref, "Channel servers must reference servers declared in the root 'servers' object", "channel-server-location")
                }
            }
        }
        root.obj("operations")?.properties?.forEach { operation ->
            val operationObj = operation.value as? ObjectNode ?: return@forEach
            val channelRef = operationObj.obj("channel")?.scalar("\$ref")
            val channelPointer = channelRef?.stringValue
            if (channelRef != null && channelPointer != null && channelPointer.startsWith("#") && !channelPointer.startsWith("#/channels/")) {
                findings += RuleFinding(channelRef, "The operation channel must reference a channel in the root 'channels' object", "operation-channel-location")
            }
            (operationObj.property("messages")?.value as? ArrayNode)?.items?.forEach { item ->
                val ref = (item as? ObjectNode)?.scalar("\$ref") ?: return@forEach
                val raw = ref.stringValue ?: return@forEach
                if (channelPointer != null && channelPointer.startsWith("#/channels/") && raw.startsWith("#") &&
                    !raw.startsWith("$channelPointer/messages/")
                ) {
                    findings += RuleFinding(ref, "Operation messages must reference messages of the operation's channel ($channelPointer)", "operation-message-channel", warning = true)
                }
            }
        }
    }

    // v2 -----------------------------------------------------------------------------------------

    private fun v2(root: ObjectNode, findings: MutableList<RuleFinding>) {
        val serverNames = root.obj("servers")?.properties?.map { it.name }?.toSet().orEmpty()
        val securitySchemes = root.obj("components")?.obj("securitySchemes")?.properties?.map { it.name }?.toSet().orEmpty()

        root.obj("servers")?.properties?.forEach { server ->
            val serverObj = server.value as? ObjectNode ?: return@forEach
            val variables = serverObj.obj("variables")?.properties?.map { it.name }?.toSet().orEmpty()
            templates(serverObj.scalar("url")).forEach { (name, start, end, scalar) ->
                if (name !in variables) findings += RuleFinding(scalar, "Server variable '$name' is not defined in 'variables'", "undefined-server-variable", warning = true, start = start, end = end)
            }
            (serverObj.property("security")?.value as? ArrayNode)?.items?.forEach { requirement ->
                (requirement as? ObjectNode)?.properties?.forEach { scheme ->
                    if (scheme.name !in securitySchemes) {
                        findings += RuleFinding(scheme.key, "Security scheme '${scheme.name}' is not defined in 'components.securitySchemes'", "undefined-security-scheme")
                    }
                }
            }
        }

        val operationIds = mutableMapOf<String, MutableList<ScalarNode>>()
        val messageIds = mutableMapOf<String, MutableList<ScalarNode>>()
        root.obj("channels")?.properties?.forEach { channel ->
            val channelObj = channel.value as? ObjectNode ?: return@forEach
            if (channel.name.contains('?') || channel.name.contains('#')) {
                findings += RuleFinding(channel.key, "Channel names must not contain URL query or fragment parts", "channel-name-url")
            }
            val parameters = channelObj.obj("parameters")?.properties?.map { it.name }?.toSet().orEmpty()
            TEMPLATE.findAll(channel.name).forEach { match ->
                val name = match.groupValues[1]
                if (name !in parameters) {
                    val offset = channel.key.contentStart + match.range.first
                    findings += RuleFinding(channel.key, "Channel parameter '$name' is not defined in 'parameters'", "undefined-channel-parameter", warning = true, start = offset, end = offset + match.value.length)
                }
            }
            (channelObj.property("servers")?.value as? ArrayNode)?.items?.forEach { item ->
                val name = (item as? ScalarNode)?.stringValue ?: return@forEach
                if (name !in serverNames) findings += RuleFinding(item, "Server '$name' is not declared in the root 'servers' object", "undefined-server")
            }
            for (verb in listOf("publish", "subscribe")) {
                val operation = channelObj.obj(verb) ?: continue
                operation.scalar("operationId")?.let { id -> id.stringValue?.let { operationIds.getOrPut(it) { mutableListOf() } += id } }
                val message = operation.obj("message") ?: continue
                val messages = (message.property("oneOf")?.value as? ArrayNode)?.items?.filterIsInstance<ObjectNode>() ?: listOf(message)
                messages.forEach { m -> m.scalar("messageId")?.let { id -> id.stringValue?.let { messageIds.getOrPut(it) { mutableListOf() } += id } } }
            }
        }
        operationIds.filterValues { it.size > 1 }.forEach { (id, nodes) ->
            nodes.forEach { findings += RuleFinding(it, "Duplicate operationId '$id'", "duplicate-operation-id") }
        }
        messageIds.filterValues { it.size > 1 }.forEach { (id, nodes) ->
            nodes.forEach { findings += RuleFinding(it, "Duplicate messageId '$id'", "duplicate-message-id") }
        }
    }

    private val COMPONENT_KEY = Regex("^[a-zA-Z0-9.\\-_]+$")
    private val NAME_KEY = Regex("^[A-Za-z0-9_\\-]+$")

    /** Map keys the specification restricts: component names, server names and parameter names. */
    private fun keyNames(root: ObjectNode, findings: MutableList<RuleFinding>) {
        fun check(map: ObjectNode?, pattern: Regex, what: String) {
            map?.properties?.filter { !pattern.matches(it.name) }?.forEach {
                findings += RuleFinding(it.key, "$what '${it.name}' must match ${pattern.pattern}", "invalid-key")
            }
        }
        root.obj("components")?.properties?.forEach { section -> check(section.value as? ObjectNode, COMPONENT_KEY, "Component name") }
        check(root.obj("servers"), NAME_KEY, "Server name")
        root.obj("channels")?.properties?.forEach { channel -> check((channel.value as? ObjectNode)?.obj("parameters"), NAME_KEY, "Parameter name") }
    }

    private fun duplicateTags(root: ObjectNode, findings: MutableList<RuleFinding>) {
        root.walk { node ->
            if (node is PropertyNode && node.name == "tags") {
                val items = (node.value as? ArrayNode)?.items ?: return@walk
                items.mapNotNull { (it as? ObjectNode)?.scalar("name") }
                    .groupBy { it.stringValue }
                    .filter { it.key != null && it.value.size > 1 }
                    .values.flatten()
                    .forEach { findings += RuleFinding(it, "Duplicate tag '${it.stringValue}'", "duplicate-tag") }
            }
        }
    }

    private data class Template(val name: String, val start: Int, val end: Int, val scalar: ScalarNode)

    private fun templates(scalar: ScalarNode?): List<Template> {
        val text = scalar?.stringValue ?: return emptyList()
        // Only exact positions for plain/quoted scalars whose raw text maps 1:1 onto the value.
        val exact = scalar.raw.length - (if (scalar.quoted) 2 else 0) == text.length
        return TEMPLATE.findAll(text).map { match ->
            val start = if (exact) scalar.contentStart + match.range.first else scalar.start
            val end = if (exact) start + match.value.length else scalar.end
            Template(match.groupValues[1], start, end, scalar)
        }.toList()
    }
}

fun ObjectNode.obj(name: String): ObjectNode? = property(name)?.value?.resolveAlias() as? ObjectNode
fun ObjectNode.scalar(name: String): ScalarNode? = property(name)?.value?.resolveAlias() as? ScalarNode

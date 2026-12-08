package com.asyncapi.lsp.semantics

import com.asyncapi.lsp.documentpath.DocumentPath
import com.asyncapi.lsp.documentpath.PathSegment
import com.asyncapi.lsp.reference.format.DocumentFormat
import com.asyncapi.lsp.spec.ComponentType
import com.asyncapi.lsp.spec.ObjectKind
import com.asyncapi.lsp.spec.ObjectKind.CHANNEL
import com.asyncapi.lsp.spec.ObjectKind.CHANNEL_BINDINGS
import com.asyncapi.lsp.spec.ObjectKind.CORRELATION_ID
import com.asyncapi.lsp.spec.ObjectKind.EXTERNAL_DOCS
import com.asyncapi.lsp.spec.ObjectKind.MESSAGE
import com.asyncapi.lsp.spec.ObjectKind.MESSAGE_BINDINGS
import com.asyncapi.lsp.spec.ObjectKind.MESSAGE_EXAMPLE
import com.asyncapi.lsp.spec.ObjectKind.MESSAGE_TRAIT
import com.asyncapi.lsp.spec.ObjectKind.OPERATION
import com.asyncapi.lsp.spec.ObjectKind.OPERATION_BINDINGS
import com.asyncapi.lsp.spec.ObjectKind.OPERATION_REPLY
import com.asyncapi.lsp.spec.ObjectKind.OPERATION_REPLY_ADDRESS
import com.asyncapi.lsp.spec.ObjectKind.OPERATION_TRAIT
import com.asyncapi.lsp.spec.ObjectKind.PARAMETER
import com.asyncapi.lsp.spec.ObjectKind.SCHEMA
import com.asyncapi.lsp.spec.ObjectKind.SECURITY_SCHEME
import com.asyncapi.lsp.spec.ObjectKind.SERVER
import com.asyncapi.lsp.spec.ObjectKind.SERVER_BINDINGS
import com.asyncapi.lsp.spec.ObjectKind.SERVER_VARIABLE
import com.asyncapi.lsp.spec.ObjectKind.TAG
import com.asyncapi.lsp.spec.SchemaStore
import com.asyncapi.lsp.spec.SpecKind

/**
 * Where each kind of AsyncAPI object may stand, per major version.
 *
 * Read one way, it answers "a `$ref` written here must point at what?". Read the other way, it
 * answers "the object at this pointer is what?". Ported from the plugin's
 * `AsyncAPISpecificationReferencesCollector` tables (v2 and v3); `reply` is an object, not a map.
 * `*` matches exactly one segment.
 */
object RefKinds {

    private class Pattern(val kind: ObjectKind, val segments: List<String>)

    private fun table(vararg rows: Pair<ObjectKind, List<String>>): List<Pattern> =
        rows.flatMap { (kind, paths) -> paths.map { Pattern(kind, it.trim('/').split('/')) } }

    // v3 -------------------------------------------------------------------------------------------

    private val V3_MESSAGES = listOf(
        "channels/*/messages/*", "components/messages/*", "components/channels/*/messages/*",
    )
    private val V3_OPERATIONS = listOf("operations/*", "components/operations/*")
    private val V3_REPLIES = V3_OPERATIONS.map { "$it/reply" } + "components/replies/*"

    private val V3: List<Pattern> = table(
        SERVER to listOf("servers/*", "channels/*/servers/*", "components/servers/*", "components/channels/*/servers/*"),
        SERVER_VARIABLE to listOf("servers/*/variables/*", "components/servers/*/variables/*", "components/serverVariables/*"),
        SERVER_BINDINGS to listOf("servers/*/bindings", "components/servers/*/bindings", "components/serverBindings/*"),
        CHANNEL to listOf("channels/*", "components/channels/*") + V3_OPERATIONS.map { "$it/channel" } + V3_REPLIES.map { "$it/channel" },
        PARAMETER to listOf("channels/*/parameters/*", "components/channels/*/parameters/*", "components/parameters/*"),
        CHANNEL_BINDINGS to listOf("channels/*/bindings", "components/channels/*/bindings", "components/channelBindings/*"),
        OPERATION to V3_OPERATIONS,
        OPERATION_TRAIT to V3_OPERATIONS.map { "$it/traits/*" } + "components/operationTraits/*",
        OPERATION_BINDINGS to V3_OPERATIONS.map { "$it/bindings" } + V3_OPERATIONS.map { "$it/traits/*/bindings" } +
            "components/operationTraits/*/bindings" + "components/operationBindings/*",
        OPERATION_REPLY to V3_REPLIES,
        OPERATION_REPLY_ADDRESS to V3_REPLIES.map { "$it/address" } + "components/replyAddresses/*",
        MESSAGE to V3_MESSAGES + V3_OPERATIONS.map { "$it/messages/*" } + V3_REPLIES.map { "$it/messages/*" },
        MESSAGE_TRAIT to V3_MESSAGES.map { "$it/traits/*" } + "components/messageTraits/*",
        MESSAGE_BINDINGS to V3_MESSAGES.map { "$it/bindings" } + "components/messageTraits/*/bindings" + "components/messageBindings/*",
        CORRELATION_ID to V3_MESSAGES.map { "$it/correlationId" } + "components/messageTraits/*/correlationId" + "components/correlationIds/*",
        SCHEMA to V3_MESSAGES.flatMap { listOf("$it/payload", "$it/headers") } +
            listOf("components/messageTraits/*/headers", "components/schemas/*"),
        SECURITY_SCHEME to listOf("servers/*/security/*", "components/servers/*/security/*", "components/securitySchemes/*") +
            V3_OPERATIONS.map { "$it/security/*" },
        TAG to listOf("info/tags/*", "servers/*/tags/*", "channels/*/tags/*", "components/tags/*") +
            V3_OPERATIONS.map { "$it/tags/*" } + V3_MESSAGES.map { "$it/tags/*" },
        EXTERNAL_DOCS to listOf("info/externalDocs", "channels/*/externalDocs", "components/externalDocs/*") +
            V3_OPERATIONS.map { "$it/externalDocs" } + V3_MESSAGES.map { "$it/externalDocs" },
        MESSAGE_EXAMPLE to V3_MESSAGES.map { "$it/examples/*" },
    )

    // v2 -------------------------------------------------------------------------------------------

    private val V2_OPERATIONS = listOf("channels/*/publish", "channels/*/subscribe")
    private val V2_MESSAGES = V2_OPERATIONS.map { "$it/message" } + V2_OPERATIONS.map { "$it/message/oneOf/*" } +
        "components/messages/*"

    private val V2: List<Pattern> = table(
        SERVER to listOf("servers/*", "components/servers/*"),
        SERVER_VARIABLE to listOf("servers/*/variables/*", "components/serverVariables/*"),
        SERVER_BINDINGS to listOf("servers/*/bindings", "components/serverBindings/*"),
        CHANNEL to listOf("channels/*", "components/channels/*"),
        PARAMETER to listOf("channels/*/parameters/*", "components/parameters/*"),
        CHANNEL_BINDINGS to listOf("channels/*/bindings", "components/channelBindings/*"),
        OPERATION_TRAIT to V2_OPERATIONS.map { "$it/traits/*" } + "components/operationTraits/*",
        OPERATION_BINDINGS to V2_OPERATIONS.map { "$it/bindings" } + "components/operationBindings/*",
        MESSAGE to V2_MESSAGES,
        MESSAGE_TRAIT to V2_MESSAGES.map { "$it/traits/*" } + "components/messageTraits/*",
        MESSAGE_BINDINGS to V2_MESSAGES.map { "$it/bindings" } + "components/messageBindings/*",
        CORRELATION_ID to V2_MESSAGES.map { "$it/correlationId" } + "components/correlationIds/*",
        SCHEMA to V2_MESSAGES.flatMap { listOf("$it/payload", "$it/headers") } +
            listOf("channels/*/parameters/*/schema", "components/schemas/*"),
        SECURITY_SCHEME to listOf("components/securitySchemes/*"),
    )

    private fun tableFor(major: Int): List<Pattern> = if (major >= 3) V3 else V2

    private fun Pattern.matches(path: DocumentPath): Boolean {
        if (segments.size != path.segments.size) return false
        return segments.zip(path.segments).all { (pattern, segment) ->
            pattern == "*" || (segment is PathSegment.Field && segment.name == pattern)
        }
    }

    /** What a `$ref` written at [path] (the object holding `$ref`) must point at, if the spec says. */
    fun expectedAt(path: DocumentPath, spec: SpecKind): ObjectKind? {
        val effective = when (spec) {
            is SpecKind.Component -> componentPrefix(spec.type).resolve(path)
            else -> path
        }
        return tableFor(spec.majorVersion.takeIf { it > 0 } ?: 3).firstOrNull { it.matches(effective) }?.kind
    }

    /** Kinds an object at [path] of a document of [spec] can be. Empty when the position says nothing. */
    fun kindsAt(path: DocumentPath, spec: SpecKind): Set<ObjectKind> {
        if (spec is SpecKind.Component && path.isRoot) return setOf(spec.type.kind)
        val effective = when (spec) {
            is SpecKind.Component -> componentPrefix(spec.type).resolve(path)
            else -> path
        }
        return tableFor(spec.majorVersion.takeIf { it > 0 } ?: 3).filter { it.matches(effective) }.map { it.kind }.toSet()
    }

    /** Pretends a component file's root sits where such a component would in a document. */
    private fun componentPrefix(type: ComponentType): DocumentPath = when (type.kind) {
        SERVER -> DocumentPath.ofFields("components", "servers", "_")
        SERVER_VARIABLE -> DocumentPath.ofFields("components", "serverVariables", "_")
        CHANNEL -> DocumentPath.ofFields("components", "channels", "_")
        MESSAGE -> DocumentPath.ofFields("components", "messages", "_")
        CORRELATION_ID -> DocumentPath.ofFields("components", "correlationIds", "_")
        MESSAGE_TRAIT -> DocumentPath.ofFields("components", "messageTraits", "_")
        OPERATION -> DocumentPath.ofFields("components", "operations", "_")
        OPERATION_TRAIT -> DocumentPath.ofFields("components", "operationTraits", "_")
        OPERATION_REPLY -> DocumentPath.ofFields("components", "replies", "_")
        OPERATION_REPLY_ADDRESS -> DocumentPath.ofFields("components", "replyAddresses", "_")
        PARAMETER -> DocumentPath.ofFields("components", "parameters", "_")
        else -> DocumentPath.ROOT
    }

    /** JSON Schema an object of [kind] must satisfy, for files that are neither documents nor components. */
    /** The spec schema an object of [kind] must satisfy in a document of [spec], if one is bundled. */
    fun schemaFor(kind: ObjectKind, spec: SpecKind): String? {
        val version = when (spec) {
            is SpecKind.Document -> spec.version
            is SpecKind.Component -> spec.version
            SpecKind.None -> return null
        }
        val base = SchemaStore.SCHEMAS_BASE
        val uri = if (spec.majorVersion >= 3) {
            val v3 = if (version in ComponentType.SUPPORTED_VERSIONS) version else "3.0.0"
            ComponentType.entries.firstOrNull { it.kind == kind }?.schemaUri(v3) ?: when (kind) {
                TAG -> "${base}v3/tag.json"
                EXTERNAL_DOCS -> "${base}v3/externalDocs.json"
                SECURITY_SCHEME -> "${base}v3/security/securitySchema.json"
                else -> null
            }
        } else {
            when (kind) {
                SERVER -> "${base}v$version/servers/server.json"
                SERVER_VARIABLE -> "${base}v$version/servers/serverVariable.json"
                CHANNEL -> "${base}v$version/channels/channelItem.json"
                PARAMETER -> "${base}v$version/channels/parameter.json"
                OPERATION -> "${base}v$version/channels/operations/operation.json"
                OPERATION_TRAIT -> "${base}v$version/channels/operations/operationTrait.json"
                MESSAGE -> "${base}v$version/channels/messages/message.json"
                MESSAGE_TRAIT -> "${base}v$version/channels/messages/messageTrait.json"
                CORRELATION_ID -> "${base}v2/channels/messages/correlationId.json"
                SECURITY_SCHEME -> "${base}v2/security/securitySchema.json"
                TAG -> "${base}v2/tag.json"
                EXTERNAL_DOCS -> "${base}v2/externalDocs.json"
                else -> null
            }
        }
        return uri?.takeIf { SchemaStore.document(it) != null }
    }

    /**
     * Port of the plugin's `ReferenceInjectability.canBeInlined`: a referenced document is inlined
     * into the referencing one, so its format must be one the referencing format can hold.
     */
    fun canBeInlined(referenced: DocumentFormat, into: DocumentFormat): Boolean = when (into) {
        DocumentFormat.JSON -> referenced == DocumentFormat.JSON || referenced == DocumentFormat.AVRO_SCHEMA
        DocumentFormat.YAML -> referenced == DocumentFormat.JSON || referenced == DocumentFormat.AVRO_SCHEMA ||
            referenced == DocumentFormat.YAML
        else -> true
    }
}

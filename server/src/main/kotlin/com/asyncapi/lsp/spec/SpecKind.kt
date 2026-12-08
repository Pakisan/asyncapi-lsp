package com.asyncapi.lsp.spec

import com.asyncapi.lsp.syntax.ObjectNode
import com.asyncapi.lsp.syntax.ScalarNode
import com.asyncapi.lsp.syntax.SyntaxNode

/**
 * The kinds of AsyncAPI objects a `$ref` can point at, a component file can hold, or a symbol can be.
 */
enum class ObjectKind(val title: String) {
    SERVER("Server"),
    SERVER_VARIABLE("Server Variable"),
    SERVER_BINDINGS("Server Bindings"),
    CHANNEL("Channel"),
    PARAMETER("Parameter"),
    CHANNEL_BINDINGS("Channel Bindings"),
    OPERATION("Operation"),
    OPERATION_TRAIT("Operation Trait"),
    OPERATION_BINDINGS("Operation Bindings"),
    OPERATION_REPLY("Operation Reply"),
    OPERATION_REPLY_ADDRESS("Operation Reply Address"),
    MESSAGE("Message"),
    MESSAGE_TRAIT("Message Trait"),
    MESSAGE_BINDINGS("Message Bindings"),
    MESSAGE_EXAMPLE("Message Example"),
    CORRELATION_ID("Correlation ID"),
    SCHEMA("Schema"),
    SECURITY_SCHEME("Security Scheme"),
    TAG("Tag"),
    EXTERNAL_DOCS("External Documentation"),
    INFO("Info"),
    ;

    val objectTitle: String get() = "$title Object"
}

/**
 * Component files: a top-level `x-asyncapi-<marker>: <version>` key says what the file holds.
 * Ported from the plugin's `AsyncAPIComponentType`.
 */
enum class ComponentType(val marker: String, val kind: ObjectKind, private val schemaPath: String) {
    SERVER("x-asyncapi-server", ObjectKind.SERVER, "v{V}/servers/server.json"),
    SERVER_VARIABLE("x-asyncapi-server-variable", ObjectKind.SERVER_VARIABLE, "v3/servers/serverVariable.json"),
    CHANNEL("x-asyncapi-channel", ObjectKind.CHANNEL, "v{V}/channels/channel.json"),
    CHANNEL_MESSAGE("x-asyncapi-channel-message", ObjectKind.MESSAGE, "v{V}/channels/messages/channelMessage.json"),
    CHANNEL_MESSAGE_CORRELATION_ID(
        "x-asyncapi-channel-message-correlation-id", ObjectKind.CORRELATION_ID,
        "v3/channels/messages/channelMessageCorrelationId.json",
    ),
    CHANNEL_MESSAGE_TRAIT(
        "x-asyncapi-channel-message-trait", ObjectKind.MESSAGE_TRAIT,
        "v{V}/channels/messages/channelMessageTrait.json",
    ),
    CHANNEL_OPERATION("x-asyncapi-channel-operation", ObjectKind.OPERATION, "v{V}/operations/operation.json"),
    CHANNEL_OPERATION_TRAIT(
        "x-asyncapi-channel-operation-trait", ObjectKind.OPERATION_TRAIT, "v{V}/operations/operationTrait.json",
    ),
    CHANNEL_OPERATION_REPLY(
        "x-asyncapi-channel-operation-reply", ObjectKind.OPERATION_REPLY, "v3/operations/operationReply.json",
    ),
    CHANNEL_OPERATION_REPLY_ADDRESS(
        "x-asyncapi-channel-operation-reply-address", ObjectKind.OPERATION_REPLY_ADDRESS,
        "v3/operations/operationReplyAddress.json",
    ),
    CHANNEL_PARAMETER(
        "x-asyncapi-channel-parameter", ObjectKind.PARAMETER, "v3/channels/channelAddressParameter.json",
    ),
    ;

    fun schemaUri(version: String): String = SchemaStore.SCHEMAS_BASE + schemaPath.replace("{V}", version)

    companion object {
        const val MARKER_PREFIX = "x-asyncapi-"
        val SUPPORTED_VERSIONS = listOf("3.0.0", "3.1.0")
        fun byMarker(marker: String): ComponentType? = entries.firstOrNull { it.marker == marker }
    }
}

/** What a JSON/YAML file is, as far as AsyncAPI is concerned. */
sealed interface SpecKind {
    /** An AsyncAPI document: top-level `asyncapi: <version>`. */
    data class Document(val version: String, val supported: Boolean) : SpecKind {
        val major: Int get() = version.substringBefore('.').toIntOrNull() ?: 0
        val schemaUri: String get() = "${SchemaStore.SCHEMAS_BASE}v$version/asyncapi.json"
    }

    /** A component file: top-level `x-asyncapi-<marker>: <version>`. */
    data class Component(val type: ComponentType, val version: String, val supported: Boolean) : SpecKind {
        val schemaUri: String get() = type.schemaUri(version)
    }

    /** Any other JSON/YAML; still gets `$ref` features. */
    data object None : SpecKind

    val schemaUriOrNull: String?
        get() = when (this) {
            is Document -> if (supported) schemaUri else null
            is Component -> if (supported) schemaUri else null
            None -> null
        }

    val majorVersion: Int
        get() = when (this) {
            is Document -> major
            is Component -> 3
            None -> 0
        }
}

/** Port of the plugin's `AsyncAPISpecificationRecognizer`, over the position-aware tree. */
object SpecRecognizer {

    val SUPPORTED_VERSIONS = listOf("2.0.0", "2.1.0", "2.2.0", "2.3.0", "2.4.0", "2.5.0", "2.6.0", "3.0.0", "3.1.0")

    /** Release candidates that still have schemas: validated, but never offered by completion. */
    val PRERELEASE_VERSIONS = listOf("2.0.0-rc1", "2.0.0-rc2")

    fun recognize(root: SyntaxNode?): SpecKind {
        val obj = root?.resolveAlias() as? ObjectNode ?: return SpecKind.None
        obj.property("asyncapi")?.let { property ->
            val version = (property.value as? ScalarNode)?.value?.toString().orEmpty()
            return SpecKind.Document(version, version in SUPPORTED_VERSIONS || version in PRERELEASE_VERSIONS)
        }
        obj.properties.firstOrNull { it.name.startsWith(ComponentType.MARKER_PREFIX) && ComponentType.byMarker(it.name) != null }
            ?.let { property ->
                val type = ComponentType.byMarker(property.name)!!
                val version = (property.value as? ScalarNode)?.value?.toString().orEmpty()
                return SpecKind.Component(type, version, version in ComponentType.SUPPORTED_VERSIONS)
            }
        return SpecKind.None
    }
}

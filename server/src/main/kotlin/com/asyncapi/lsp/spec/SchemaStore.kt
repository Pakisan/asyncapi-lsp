package com.asyncapi.lsp.spec

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.BooleanNode
import com.networknt.schema.JsonSchema
import com.networknt.schema.JsonSchemaFactory
import com.networknt.schema.PathType
import com.networknt.schema.SchemaLocation
import com.networknt.schema.SchemaValidatorsConfig
import com.networknt.schema.SpecVersion
import org.apache.logging.log4j.LogManager
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/** A schema node together with the URI its relative `$ref`s resolve against. */
data class SchemaRef(val node: JsonNode, val base: URI) {
    val isTrue: Boolean get() = node.isBoolean && node.booleanValue() || node.isObject && node.isEmpty
    val isFalse: Boolean get() = node.isBoolean && !node.booleanValue()
}

/**
 * The AsyncAPI JSON Schemas bundled from asyncapi/spec-json-schemas (draft-07).
 *
 * The schemas identify each other as `http://localhost:8000/draft-07/...`; that prefix is mapped
 * to the classpath, so nothing is ever fetched over the network.
 */
object SchemaStore {
    const val ID_PREFIX = "http://localhost:8000/draft-07/"
    const val SCHEMAS_BASE = "${ID_PREFIX}schemas/"
    private const val CLASSPATH_PREFIX = "schemas/draft-07/"

    private val log = LogManager.getLogger(SchemaStore::class.java)
    private val mapper = ObjectMapper()
    private val raw = ConcurrentHashMap<String, JsonNode>()
    private val compiled = ConcurrentHashMap<String, JsonSchema>()

    private val factory: JsonSchemaFactory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V7) { builder ->
        builder.schemaMappers { it.mapPrefix(ID_PREFIX, "classpath:$CLASSPATH_PREFIX") }
    }

    private val config: SchemaValidatorsConfig = SchemaValidatorsConfig.builder()
        .pathType(PathType.JSON_POINTER)
        .formatAssertionsEnabled(true)
        .build()

    /** Compiled validator for the schema at [uri]. */
    fun validator(uri: String): JsonSchema = compiled.computeIfAbsent(uri) {
        factory.getSchema(SchemaLocation.of(uri), config).also { it.initializeValidators() }
    }

    /** Raw schema document at [uri] (no fragment), or `null` when it is not bundled. */
    fun document(uri: String): JsonNode? {
        val key = uri.substringBefore('#')
        raw[key]?.let { return it }
        if (!key.startsWith(ID_PREFIX)) return null
        val resource = CLASSPATH_PREFIX + key.removePrefix(ID_PREFIX)
        val stream = SchemaStore::class.java.classLoader.getResourceAsStream(resource) ?: run {
            log.debug("Schema {} is not bundled", key)
            return null
        }
        val node = stream.use { mapper.readTree(it) }
        raw[key] = node
        return node
    }

    /** Root of the schema at [uri]. */
    fun root(uri: String): SchemaRef? = document(uri)?.let { SchemaRef(it, URI(uri.substringBefore('#'))) }

    /** Follows one `$ref` found in [from]. Unknown targets resolve to the permissive `true` schema. */
    fun resolveRef(ref: String, from: URI): SchemaRef {
        val target = try {
            from.resolve(ref)
        } catch (_: Exception) {
            return SchemaRef(BooleanNode.TRUE, from)
        }
        val documentUri = URI(target.scheme, target.schemeSpecificPart, null)
        val document = document(documentUri.toString()) ?: return SchemaRef(BooleanNode.TRUE, documentUri)
        val fragment = target.fragment
        if (fragment.isNullOrEmpty()) return SchemaRef(document, documentUri)
        val node = document.at(fragment)
        return SchemaRef(if (node.isMissingNode) BooleanNode.TRUE else node, documentUri)
    }

    /** Short spec-page anchor for a schema title such as "AsyncAPI v3.0.0 - Server". */
    fun specLink(version: String?, title: String?): String? {
        if (version == null || title == null) return null
        val objectName = title.substringAfterLast(" - ", "").takeIf { it.isNotBlank() } ?: return null
        val anchor = objectName.replace(" ", "").replace("Map", "").replaceFirstChar { it.lowercase() } + "Object"
        return "https://www.asyncapi.com/docs/reference/specification/v$version#$anchor"
    }
}

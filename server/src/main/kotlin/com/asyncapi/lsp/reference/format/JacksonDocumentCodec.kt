// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference.format

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator

/**
 * The codecs for every format that has a JSON shape, all of which are Jackson with a different
 * factory underneath.
 *
 * They are grouped in one file because they differ only in what they declare about themselves -
 * the reading and writing is the same code - and splitting three near identical classes across
 * three files hides that.
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
abstract class JacksonDocumentCodec(
    private val objectMapper: ObjectMapper,
) : DocumentCodec {

    override fun parse(text: String): JsonNode? = objectMapper.readTree(text)

    override fun write(tree: JsonNode): String = objectMapper.writeValueAsString(tree)

    companion object {

        /**
         * Mappers are expensive to build and safe to share once configured, so one instance of
         * each is created here and reused for every document.
         */
        internal val JSON_MAPPER: ObjectMapper = ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT)

        internal val YAML_MAPPER: ObjectMapper = ObjectMapper(
            YAMLFactory()
                // A resolved fragment is shown to the user, so it should read like the document it
                // came from rather than like a YAML stream.
                .disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER)
                .enable(YAMLGenerator.Feature.MINIMIZE_QUOTES),
        )
    }
}

/** JSON documents. */
object JsonDocumentCodec : JacksonDocumentCodec(JSON_MAPPER) {
    override val format = DocumentFormat.JSON
    override val mediaTypes = setOf("application/json", "text/json", "application/schema+json")
    override val fileExtensions = setOf("json")
}

/** YAML documents. */
object YamlDocumentCodec : JacksonDocumentCodec(YAML_MAPPER) {
    override val format = DocumentFormat.YAML
    override val mediaTypes = setOf("application/yaml", "text/yaml", "application/x-yaml", "text/x-yaml")
    override val fileExtensions = setOf("yaml", "yml")
}

/**
 * Avro schemas, which are JSON documents that mean something specific.
 *
 * Read with the JSON mapper, kept as a format of their own so that whatever consumes a resolved
 * reference - a validator, a rendering panel - can tell an Avro schema from an arbitrary JSON
 * document without inspecting its content.
 */
object AvroSchemaDocumentCodec : JacksonDocumentCodec(JSON_MAPPER) {
    override val format = DocumentFormat.AVRO_SCHEMA
    override val mediaTypes = setOf("application/vnd.apache.avro+json", "application/vnd.apache.avro")
    override val fileExtensions = setOf("avsc")
}

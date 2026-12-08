// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference.format

/**
 * The formats a referenced document can be written in.
 *
 * A format decides two independent things, and the distinction matters:
 *
 * - **how the text is parsed** - handled by the [DocumentCodec] registered for the format;
 * - **whether an element inside it can be addressed** - answered by [addressableByPointer].
 *
 * A specification may reference a schema in any of these, and the reference machinery deliberately
 * treats them all the same way up to the moment the fragment has to be extracted. That is where
 * they part company: a JSON Pointer means something in a document that has a JSON shape, and means
 * nothing in an XML one.
 *
 * ### Adding a format
 *
 * A new format is a new constant here plus one [DocumentCodec] registered in [FormatRegistry],
 * which is also where its media types and file extensions are declared. Nothing else in the
 * resolution chain needs to change - sources hand over text and a media type, and fragment
 * extraction is selected from [addressableByPointer].
 *
 * @property addressableByPointer whether a `#/pointer/into/the/document` fragment can be resolved
 *           against a document of this format. When `false`, a reference carrying a fragment fails
 *           with [com.asyncapi.lsp.reference.ReferenceError.FragmentNotSupported] and a
 *           reference without one resolves to the whole document as text
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
enum class DocumentFormat(val addressableByPointer: Boolean) {

    /** A JSON document - `.json`, `application/json`. */
    JSON(addressableByPointer = true),

    /** A YAML document - `.yaml`, `.yml`, `application/yaml`, `text/yaml`. */
    YAML(addressableByPointer = true),

    /**
     * An Avro schema - `.avsc`, `application/vnd.apache.avro+json`.
     *
     * Parsed as JSON, because that is what an Avro schema is written in, but kept as a format of
     * its own: what a validator and a rendering panel do with an Avro schema is not what they do
     * with an arbitrary JSON document, and that distinction is lost the moment the two are merged.
     */
    AVRO_SCHEMA(addressableByPointer = true),

    /**
     * An XML document - `.xml`, `application/xml`, `text/xml`.
     *
     * Resolved as text. Projecting XML onto a JSON tree so that JSON Pointers would work against
     * it loses attributes, namespaces and element order, and every one of those matters to the
     * consumers of a referenced XML document. Rather than resolve a reference into something
     * subtly different from what the author wrote, a fragment against XML is reported as
     * unsupported. See [com.asyncapi.lsp.reference.fragment.NoFragmentExtractor].
     */
    XML(addressableByPointer = false),

    /** An XML Schema - `.xsd`, `application/xml`. Resolved as text, for the reason given on [XML]. */
    XSD(addressableByPointer = false),

    /**
     * A document whose format could not be determined from its media type, its extension or its
     * content.
     *
     * It still resolves - the text is returned as it was received, so the user can look at it -
     * but nothing is parsed and no fragment can be addressed.
     */
    UNKNOWN(addressableByPointer = false),
    ;
}

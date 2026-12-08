// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference.format

import com.fasterxml.jackson.databind.JsonNode

/**
 * Knows how to read one [DocumentFormat], and how to declare itself to [FormatRegistry].
 *
 * A codec answers three things about its format: which media types and file extensions name it,
 * how its text becomes a JSON tree, and how a piece of that tree becomes text again. The last one
 * is needed because a reference that addresses a fragment resolves to that fragment *as text*, and
 * the text should look like the document it came from - a fragment of a YAML file reads as YAML,
 * not as JSON.
 *
 * ### Formats without a JSON shape
 *
 * A codec may legitimately be unable to parse: [parse] returns `null` for XML and XSD. Such a
 * format still resolves - the document text is returned untouched - but fragments cannot be
 * addressed inside it, which [DocumentFormat.addressableByPointer] declares and
 * [com.asyncapi.lsp.reference.fragment.NoFragmentExtractor] enforces.
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
interface DocumentCodec {

    /** The format this codec reads. Exactly one codec per format is registered. */
    val format: DocumentFormat

    /**
     * Media types that name this format, lowercase and without parameters.
     *
     * A media type is claimed by at most one codec. Where two formats share one - `application/xml`
     * names both XML and XSD - the more general format claims it and the other is recognised by
     * its file extension.
     */
    val mediaTypes: Set<String>

    /** File extensions that name this format, lowercase and without the leading dot. */
    val fileExtensions: Set<String>

    /**
     * Reads the document text into a JSON tree, or answers `null` when this format has no JSON
     * shape.
     *
     * @throws Exception when the text is not valid for this format. The caller turns that into a
     *         [com.asyncapi.lsp.reference.ReferenceError.ParseFailure]; codecs are not
     *         expected to catch their parser's exceptions themselves
     */
    fun parse(text: String): JsonNode?

    /**
     * Writes a piece of a parsed document back to text, in this codec's own format.
     *
     * Only called for a format that [parse]s, and only for the fragment a reference addressed.
     */
    fun write(tree: JsonNode): String
}

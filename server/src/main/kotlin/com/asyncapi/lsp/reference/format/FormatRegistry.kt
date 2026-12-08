// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference.format

import java.net.URI

/**
 * Decides what a referenced document is written in, and holds the codec that can read it.
 *
 * ### How the format is decided
 *
 * Three signals, consulted in this order, because that is the order of how much they can be
 * trusted:
 *
 * 1. **The media type the source reported.** A server that says `application/vnd.apache.avro+json`
 *    is stating a fact about the document it just sent, and no guess can beat that. Parameters are
 *    removed first, so `application/vnd.apache.avro+json;version=1.9.0` and
 *    `application/json; charset=utf-8` are recognised like their bare forms. Only HTTP produces
 *    this signal; a filesystem has nothing to say here.
 * 2. **The file extension of the URI.** Reliable in practice and the only signal that separates an
 *    `.xsd` from any other XML document, since both are served as `application/xml`.
 * 3. **The first characters of the content.** The last resort, for a server that reports
 *    `text/plain` or `application/octet-stream` for everything, or a file with no extension.
 *
 * If all three say nothing, the document still resolves - as [DocumentFormat.UNKNOWN] text, which
 * the user can at least look at.
 *
 * ### Extending
 *
 * A new format is a new [DocumentCodec] added to [DEFAULT], declaring its media types and
 * extensions. Detection needs no change: it is driven entirely by what the registered codecs
 * declare. Only a format that can be recognised *neither* by media type *nor* by extension would
 * need a new rule in [sniff], and content sniffing is deliberately kept small - it is the signal
 * most likely to be wrong.
 *
 * ### Thread safety
 *
 * A registry is immutable once built, and the codecs it holds are stateless, so one instance
 * serves every thread. [DEFAULT] is that instance for the plugin; a test or another plugin can
 * build its own with [of].
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
class FormatRegistry private constructor(codecs: List<DocumentCodec>) {

    private val codecsByFormat: Map<DocumentFormat, DocumentCodec> = codecs.associateBy { it.format }
    private val formatsByMediaType: Map<String, DocumentFormat> =
        codecs.flatMap { codec -> codec.mediaTypes.map { it to codec.format } }.toMap()
    private val formatsByFileExtension: Map<String, DocumentFormat> =
        codecs.flatMap { codec -> codec.fileExtensions.map { it to codec.format } }.toMap()

    /**
     * The codec that reads [format].
     *
     * Every format known to this registry has one, so this never fails for a format that came out
     * of [detect].
     */
    fun codecFor(format: DocumentFormat): DocumentCodec =
        codecsByFormat[format]
            ?: error("No codec is registered for $format - register one in FormatRegistry.DEFAULT")

    /**
     * Works out how [text], read from [documentUri] and described as [mediaType], is written.
     *
     * See the class documentation for why the signals are consulted in this order.
     *
     * @param mediaType what the source reported, or `null` when it had nothing to report. May
     *        still carry parameters; they are removed here
     */
    fun detect(documentUri: URI, mediaType: String?, text: String): DocumentFormat {
        // 1. What the source said the document is.
        normaliseMediaType(mediaType)?.let { normalisedMediaType ->
            formatsByMediaType[normalisedMediaType]?.let { return it }
        }

        // 2. What the document is called.
        fileExtensionOf(documentUri)?.let { extension ->
            formatsByFileExtension[extension]?.let { return it }
        }

        // 3. What the document looks like.
        return sniff(text)
    }

    companion object {

        /** How much of the document content sniffing is allowed to look at. */
        private const val SNIFFED_PREFIX_LENGTH = 1024

        /** Marks an XML document as a schema; see [sniff]. */
        private val XML_SCHEMA_MARKER = Regex("<[A-Za-z0-9_.\\-]*:?schema[\\s>]", RegexOption.IGNORE_CASE)

        /**
         * The registry the plugin uses.
         *
         * The order the codecs are listed in does not matter - each one claims its own media types
         * and extensions, and a clash between two would be a bug in what they declare rather than
         * something resolved by ordering.
         */
        val DEFAULT: FormatRegistry = of(
            JsonDocumentCodec,
            YamlDocumentCodec,
            AvroSchemaDocumentCodec,
            XmlDocumentCodec,
            XsdDocumentCodec,
            UnknownDocumentCodec,
        )

        /** Builds a registry from an explicit set of codecs, for tests and for other plugins. */
        fun of(vararg codecs: DocumentCodec): FormatRegistry = FormatRegistry(codecs.toList())

        /**
         * Reduces a media type to the part that identifies the format: lowercase, no parameters,
         * no surrounding whitespace.
         *
         * `application/vnd.apache.avro+json;version=1.9.0` becomes
         * `application/vnd.apache.avro+json`, and `application/json; charset=utf-8` becomes
         * `application/json`. The parameters are not lost information for this purpose - the
         * charset was already applied while decoding the bytes, and a version tells a validator
         * something but tells a parser nothing.
         */
        fun normaliseMediaType(mediaType: String?): String? =
            mediaType?.substringBefore(';')?.trim()?.lowercase()?.ifEmpty { null }

        /** The lowercase file extension of a URI's last path segment, or `null` when it has none. */
        private fun fileExtensionOf(documentUri: URI): String? {
            val fileName = (documentUri.path ?: documentUri.schemeSpecificPart ?: return null)
                .substringAfterLast('/')
            if (!fileName.contains('.')) return null
            return fileName.substringAfterLast('.').lowercase().ifEmpty { null }
        }

        /**
         * Guesses a format from the first characters of a document.
         *
         * Only the shapes that can be told apart reliably are recognised: a JSON document starts
         * with `{` or `[`, an XML one with `<`. Everything else that is not blank is assumed to be
         * YAML, which is both the most common format in these specifications and the most
         * forgiving guess - a YAML parser reads JSON as well, so the fallback stays useful even
         * when it is wrong.
         *
         * An XML document naming a `schema` element is reported as an XSD. That distinction cannot
         * be made from the media type - both are `application/xml` - so it is worth making here,
         * even though it is a heuristic.
         */
        private fun sniff(text: String): DocumentFormat {
            val prefix = text.take(SNIFFED_PREFIX_LENGTH).trimStart('﻿', ' ', '\t', '\n', '\r')
            return when {
                prefix.isEmpty() -> DocumentFormat.UNKNOWN
                prefix.startsWith('{') || prefix.startsWith('[') -> DocumentFormat.JSON
                prefix.startsWith('<') ->
                    if (XML_SCHEMA_MARKER.containsMatchIn(prefix)) DocumentFormat.XSD else DocumentFormat.XML
                else -> DocumentFormat.YAML
            }
        }
    }
}

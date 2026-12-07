// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference

import com.asyncapi.lsp.reference.format.DocumentFormat
import com.fasterxml.jackson.databind.JsonNode
import java.net.URI

/**
 * What a successfully resolved reference produced.
 *
 * This is the boundary of the reference machinery: everything before it is about *finding* the
 * content, everything after it is about *interpreting* the content, and neither side knows about
 * the other. In particular, this type carries no AsyncAPI in it - which is what allows the same
 * resolver to serve an OpenAPI, OpenRPC or Arazzo plugin unchanged.
 *
 * ### What consumers do with it
 *
 * - **A navigation tree** converts [tree] into its own model type
 *   (`objectMapper.convertValue(content.tree, typeReference)`) and builds child nodes from it.
 * - **A validator** is handed [text] and [format] and reports its findings separately. Validation
 *   is deliberately not part of resolution: a document can resolve perfectly and still be invalid,
 *   and those two answers belong to two different parts of the UI.
 * - **A read only panel** shows [text] when there is nothing better to show, which is what makes
 *   XML and XSD references still useful even though they cannot be parsed.
 *
 * ### Deliberately not tied to the reference that produced it
 *
 * A document is one thing however many references name it. Keeping the reference out of this value
 * is what lets one loaded document be shared between every reference into it - by the cache, and by
 * the coalescing that collapses concurrent requests for the same document into one - without any of
 * them disagreeing about which reference the shared copy "belongs" to.
 *
 * @property uri absolute URI of the document this content came from. Used for messages, for
 *           "open in editor" style actions, and as the base URI when a reference *inside* this
 *           content is resolved in turn
 * @property format how the text was interpreted
 * @property mediaType the media type the source reported, with its parameters removed
 *           (`application/vnd.apache.avro+json;version=1.9.0` arrives here as
 *           `application/vnd.apache.avro+json`), or `null` when the source had none to report -
 *           which is always the case for files
 * @property text the content as text. After a fragment has been extracted this is the fragment
 *           re-serialised in the document's own format, not the whole document
 * @property tree the resolved content parsed into a JSON tree, or `null` for a format that has no
 *           JSON shape ([DocumentFormat.XML], [DocumentFormat.XSD], [DocumentFormat.UNKNOWN])
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
data class ResolvedContent(
    val uri: URI,
    val format: DocumentFormat,
    val mediaType: String?,
    val text: String,
    val tree: JsonNode?,
) {

    /**
     * `true` when this content has a JSON shape and can therefore be converted into a model type
     * or walked further in search of nested references.
     */
    val structured: Boolean get() = tree != null
}

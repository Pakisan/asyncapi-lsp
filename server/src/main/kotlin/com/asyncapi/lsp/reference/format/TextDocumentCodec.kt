// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference.format

import com.fasterxml.jackson.databind.JsonNode

/**
 * The codecs for formats that resolve to text and are not parsed.
 *
 * XML and XSD could be projected onto a JSON tree so that JSON Pointers would appear to work
 * against them, but the projection loses attributes, namespaces and element order - all of which
 * matter to whatever consumes the referenced document. Resolving a reference into something subtly
 * different from what the author wrote is worse than admitting the fragment cannot be addressed,
 * so these codecs parse nothing and their format declares
 * [DocumentFormat.addressableByPointer] as `false`.
 *
 * If projecting XML onto JSON is ever wanted, it belongs here: give these codecs a real [parse]
 * built on `jackson-dataformat-xml`, flip the flag on the format, and register an XML aware
 * fragment extractor. Nothing else in the resolution chain needs to change.
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
abstract class TextDocumentCodec : DocumentCodec {

    /** Always `null`: the document is carried as text and never turned into a tree. */
    override fun parse(text: String): JsonNode? = null

    /**
     * Never called - [parse] answers `null`, so no tree of this format ever exists to be written
     * back.
     */
    override fun write(tree: JsonNode): String =
        throw UnsupportedOperationException("$format documents are resolved as text and never re-serialised")
}

/** XML documents. */
object XmlDocumentCodec : TextDocumentCodec() {
    override val format = DocumentFormat.XML
    override val mediaTypes = setOf("application/xml", "text/xml")
    override val fileExtensions = setOf("xml")
}

/**
 * XML Schema documents.
 *
 * Declares no media type: an XSD is served as `application/xml` like any other XML document, and
 * that media type is claimed by [XmlDocumentCodec]. An `.xsd` reference is therefore recognised by
 * its extension, which is also the only signal that distinguishes the two in practice.
 */
object XsdDocumentCodec : TextDocumentCodec() {
    override val format = DocumentFormat.XSD
    override val mediaTypes = emptySet<String>()
    override val fileExtensions = setOf("xsd")
}

/**
 * The codec used when nothing identified the document.
 *
 * Registered so that every format has one and no caller has to handle a missing codec, and so that
 * an unidentified document still resolves as text instead of failing outright - seeing the content
 * is usually enough for the user to work out what the reference should have said.
 */
object UnknownDocumentCodec : TextDocumentCodec() {
    override val format = DocumentFormat.UNKNOWN
    override val mediaTypes = emptySet<String>()
    override val fileExtensions = emptySet<String>()
}

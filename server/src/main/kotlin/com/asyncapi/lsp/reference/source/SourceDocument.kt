// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference.source

import java.net.URI

/**
 * A document exactly as a [ContentSource] produced it: text, and whatever the source knows about
 * how to read that text.
 *
 * Sources are deliberately kept ignorant of formats. Reading a file and fetching a URL have
 * nothing in common with deciding whether the result is YAML or an Avro schema, and keeping the
 * two apart is what allows a new format to be supported without touching a single source, and a
 * new source to be added without teaching it about formats.
 *
 * @property uri absolute URI the text was read from, after any redirects. May differ from the URI
 *           that was requested, which is why it is reported back rather than assumed
 * @property text the document, decoded to text
 * @property mediaType the media type the source could report, already reduced to its essential
 *           part - `application/vnd.apache.avro+json;version=1.9.0` arrives here as
 *           `application/vnd.apache.avro+json` - or `null` when the source has no such notion.
 *           A filesystem has none; an HTTP response usually does
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
data class SourceDocument(
    val uri: URI,
    val text: String,
    val mediaType: String? = null,
)

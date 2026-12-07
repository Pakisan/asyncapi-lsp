// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference

import com.asyncapi.lsp.reference.format.FormatRegistry
import com.asyncapi.lsp.reference.source.ContentSource
import com.asyncapi.lsp.reference.source.SourceDocument
import com.asyncapi.lsp.reference.source.SourceLoadResult
import java.net.URI

/**
 * Loads a document by picking the source that can reach it, then reading the text it produced.
 *
 * The two steps are the only thing this class does, and they are strictly ordered:
 *
 * 1. **Reach the document.** The source is chosen from the *scheme of the resolved URI*, never
 *    from how the reference was written - see [com.asyncapi.lsp.reference.source.ContentSource]
 *    for the case where those two differ.
 * 2. **Understand the text.** The format is decided by [FormatRegistry] from the media type the
 *    source reported, the file extension, and finally the content itself; the codec for that format
 *    turns the text into a tree, or declares that this format has no tree.
 *
 * A parse failure is reported as [ReferenceError.ParseFailure] rather than thrown, because a
 * referenced document being unreadable is an ordinary thing to have to tell the user about.
 *
 * @param sources every way a document can be reached, tried in order
 * @param formats decides how a document's text is read
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
class SourceDocumentLoader(
    private val sources: List<ContentSource>,
    private val formats: FormatRegistry = FormatRegistry.DEFAULT,
) : DocumentLoader {

    override suspend fun load(documentUri: URI, reference: ReferenceUri): DocumentLoadOutcome {
        // Step 1: reach the document.
        val source = sources.firstOrNull { it.supports(documentUri) }
            ?: return DocumentLoadOutcome.Failed(
                ReferenceError.MalformedReference(
                    reference.raw,
                    "nothing can read a '${documentUri.scheme}' location",
                ),
            )

        return when (val loadResult = source.load(documentUri, reference)) {
            is SourceLoadResult.Failed -> DocumentLoadOutcome.Failed(loadResult.error)
            is SourceLoadResult.AccessDecisionRequired ->
                DocumentLoadOutcome.AccessDecisionRequired(loadResult.host, loadResult.url)
            // Step 2: understand the text.
            is SourceLoadResult.Loaded -> parse(loadResult.document)
        }
    }

    /** Decides the format of a loaded document and parses it, if that format has a tree. */
    private fun parse(sourceDocument: SourceDocument): DocumentLoadOutcome {
        val format = formats.detect(sourceDocument.uri, sourceDocument.mediaType, sourceDocument.text)
        val codec = formats.codecFor(format)

        val tree = try {
            codec.parse(sourceDocument.text)
        } catch (parseFailure: Exception) {
            return DocumentLoadOutcome.Failed(
                ReferenceError.ParseFailure(
                    uri = sourceDocument.uri,
                    format = format,
                    detail = parseFailure.message ?: parseFailure::class.simpleName.orEmpty(),
                    cause = parseFailure,
                ),
            )
        }

        return DocumentLoadOutcome.Loaded(
            ResolvedContent(
                uri = sourceDocument.uri,
                format = format,
                mediaType = sourceDocument.mediaType,
                text = sourceDocument.text,
                tree = tree,
            ),
        )
    }
}

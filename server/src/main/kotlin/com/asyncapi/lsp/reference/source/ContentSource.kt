// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference.source

import com.asyncapi.lsp.reference.ReferenceUri
import java.net.URI

/**
 * Reads the text of a document, given where that document is.
 *
 * One source per way of reaching a document: the filesystem, HTTP. Sources know nothing about
 * formats, fragments, caching policy or the UI - they answer one question, "what does the document
 * at this URI say?", and report failure as a value rather than as an exception.
 *
 * ### Selection is by scheme, not by how the reference was written
 *
 * A source is chosen from the scheme of the **resolved** document URI, never from
 * [com.asyncapi.lsp.reference.ReferenceKind]. The two differ in a case that genuinely
 * occurs: a relative path such as `./messages.yaml` is written like a file reference, but when it
 * appears inside a document that was itself downloaded it names another document on that same
 * server and must be fetched over HTTP. Resolving the URI first and dispatching on its scheme
 * afterwards is what gets that right - see
 * [com.asyncapi.lsp.reference.ReferenceLocations].
 *
 * ### Adding a source
 *
 * Implement this interface, declare the schemes it serves in [supports], and register it with the
 * resolver. Report every expected failure as [SourceLoadResult.Failed] carrying a
 * [com.asyncapi.lsp.reference.ReferenceError] that names what the user can do about it.
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
interface ContentSource {

    /** Human readable name, used in logs and in "resolved via …" style diagnostics. */
    val name: String

    /**
     * `true` when this source can read documents at [documentUri].
     *
     * Implementations decide on the scheme alone. Whether the document actually exists is not a
     * question for this method - that is what [load] answers.
     */
    fun supports(documentUri: URI): Boolean

    /**
     * Reads the document at [documentUri].
     *
     * Called off the event dispatch thread; implementations are free to block, and are expected to
     * honour cancellation of the coroutine that calls them.
     *
     * @param documentUri absolute, normalised URI of the document to read
     * @param reference the reference that led here, for error messages that name what the author
     *        actually wrote rather than the URI it was resolved into
     */
    suspend fun load(documentUri: URI, reference: ReferenceUri): SourceLoadResult
}

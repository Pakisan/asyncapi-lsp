// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference.source

import com.asyncapi.lsp.reference.ReferenceError
import java.net.URI

/**
 * What asking a [ContentSource] for a document produced.
 *
 * A source never throws for an outcome it expected. A missing file and a `404` are ordinary
 * answers that the UI has to render, not exceptional conditions, and turning them into values here
 * is what lets the resolver treat every source the same way.
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
sealed interface SourceLoadResult {

    /** The document was read. */
    data class Loaded(val document: SourceDocument) : SourceLoadResult

    /** The document could not be read; [error] names the reason in a form the UI can act on. */
    data class Failed(val error: ReferenceError) : SourceLoadResult

    /**
     * The source refuses to act until the user decides whether this location may be reached.
     *
     * Reported by [HttpContentSource] for a host with no recorded decision. Nothing has been sent:
     * the source stops *before* the request, so a document can never cause a request to a host the
     * user has not agreed to.
     *
     * Kept as a source outcome rather than as a resolver rule so that a future source needing a
     * similar up-front agreement - credentials for a private catalog, say - can reuse it without
     * the resolver learning anything new.
     *
     * @property host the host a decision is being asked about; a decision covers the whole host,
     *           not the single URL
     * @property url the exact URL that would be fetched once permission is given
     */
    data class AccessDecisionRequired(val host: String, val url: URI) : SourceLoadResult
}

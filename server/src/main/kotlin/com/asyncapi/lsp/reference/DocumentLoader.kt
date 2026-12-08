// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference

import java.net.URI

/**
 * Produces the whole document at a URI, ready to be addressed.
 *
 * Separated from [ReferenceResolver] because loading a document and addressing a fragment inside it
 * have different costs and different scopes. Loading is expensive, per *document*, and worth
 * sharing between everything that names it; addressing a fragment is cheap and per *reference*.
 * Splitting them along that line is what makes caching and request coalescing possible without
 * either of them knowing about fragments.
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
interface DocumentLoader {

    /**
     * Reads and parses the whole document at [documentUri].
     *
     * @param documentUri absolute, normalised URI of the document
     * @param reference the reference that led here, used only to build error messages that name
     *        what the author wrote
     */
    suspend fun load(documentUri: URI, reference: ReferenceUri): DocumentLoadOutcome
}

/**
 * What loading a document produced.
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
sealed interface DocumentLoadOutcome {

    /** The document was read and parsed. */
    data class Loaded(val document: ResolvedContent) : DocumentLoadOutcome

    /** The document could not be read or parsed. */
    data class Failed(val error: ReferenceError) : DocumentLoadOutcome

    /**
     * Nothing was attempted, because the user has not yet said whether [host] may be reached.
     *
     * Passed straight through to
     * [ReferenceResolution.AwaitingAccessDecision]; see
     * [com.asyncapi.lsp.reference.source.SourceLoadResult.AccessDecisionRequired] for why
     * this is an outcome rather than a failure.
     */
    data class AccessDecisionRequired(val host: String, val url: URI) : DocumentLoadOutcome
}

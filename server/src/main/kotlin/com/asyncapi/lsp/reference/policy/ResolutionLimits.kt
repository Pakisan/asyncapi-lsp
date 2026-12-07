// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference.policy

/**
 * The bounds resolution works within.
 *
 * Every one of these guards a way a well meaning document can otherwise cost more than it should:
 * a reference chain that never ends, a server that accepts a connection and then says nothing, a
 * URL that turns out to serve a video rather than a schema. None of them is a validation rule -
 * they do not describe what a correct document looks like, only how much effort is spent finding
 * out.
 *
 * Held as a value rather than read from settings inside the resolver, so that the resolver stays
 * usable without an IDE and so a test can set a limit of two instead of twenty.
 *
 * @property maxDepth how many references may be followed from the opened document before the chain
 *           is reported as too deep. Cycles are caught separately and exactly, by identity; this
 *           catches the other case - a chain that is not a loop but is unreasonably long
 * @property connectTimeoutMillis how long to wait for a connection to be established
 * @property readTimeoutMillis how long to wait for the complete response once connected. The
 *           previous implementation set only a connect timeout, which left a request to a server
 *           that connects and then stalls hanging until the coroutine was cancelled
 * @property maxDocumentSizeBytes how large a fetched document may be. A response beyond this is
 *           abandoned rather than read to the end
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
data class ResolutionLimits(
    val maxDepth: Int = DEFAULT_MAX_DEPTH,
    val connectTimeoutMillis: Long = DEFAULT_CONNECT_TIMEOUT_MILLIS,
    val readTimeoutMillis: Long = DEFAULT_READ_TIMEOUT_MILLIS,
    val maxDocumentSizeBytes: Long = DEFAULT_MAX_DOCUMENT_SIZE_BYTES,
) {

    companion object {
        const val DEFAULT_MAX_DEPTH: Int = 20
        const val DEFAULT_CONNECT_TIMEOUT_MILLIS: Long = 10_000
        const val DEFAULT_READ_TIMEOUT_MILLIS: Long = 15_000

        /** 8 MiB: far more than any schema, far less than anything worth downloading by accident. */
        const val DEFAULT_MAX_DOCUMENT_SIZE_BYTES: Long = 8L * 1024 * 1024
    }
}

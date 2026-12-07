// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference.cache

import com.asyncapi.lsp.reference.source.SourceDocument
import java.net.URI

/**
 * Remembers documents that were fetched, so the same document is not fetched again.
 *
 * ### What is cached, and what is not
 *
 * Whole documents, keyed by their URI - never fragments. A document is fetched once and every
 * reference into it, however many fragments they address, is answered from that one copy. Files on
 * disk are not cached here: the IDE's virtual file system already holds their content and, more
 * importantly, knows when it changed, and a second cache in front of it could only ever be wrong.
 *
 * ### The state of this today
 *
 * [NoopDocumentCache] is what the plugin uses right now, so every remote reference is fetched when
 * it is resolved. The interface exists in its final shape anyway, and
 * [com.asyncapi.lsp.reference.source.HttpContentSource] already calls it on both sides of
 * every request, so switching to a real implementation is a matter of constructing the source with
 * a different cache and nothing else.
 *
 * The intended implementation is a disk backed store under the IDE's system directory, keyed by
 * URI, holding the response together with its validators. [CachedDocument] already carries those
 * validators for that reason: with them a revalidating cache sends `If-None-Match` /
 * `If-Modified-Since` and treats a `304` as a hit, which keeps a catalog that changes rarely from
 * being downloaded on every project open while still noticing when it does change.
 *
 * ### Thread safety
 *
 * Called from background threads resolving several references at once. Implementations must be
 * safe for concurrent use.
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
interface DocumentCache {

    /** The stored copy of the document at [documentUri], or `null` when there is none. */
    fun find(documentUri: URI): CachedDocument?

    /** Stores, or replaces, the copy of the document at [documentUri]. */
    fun store(documentUri: URI, entry: CachedDocument)

    /** Forgets the document at [documentUri], so the next reference to it is fetched again. */
    fun invalidate(documentUri: URI)

    /** Forgets everything. */
    fun clear()
}

/**
 * A document as it was stored, together with what the server said about its version.
 *
 * @property document the document itself
 * @property entityTag the `ETag` header of the response that produced it, when it had one
 * @property lastModified the `Last-Modified` header of that response, when it had one
 * @property storedAtEpochMillis when this entry was written, for an implementation that expires
 *           entries by age rather than by revalidating them
 */
data class CachedDocument(
    val document: SourceDocument,
    val entityTag: String? = null,
    val lastModified: String? = null,
    val storedAtEpochMillis: Long = System.currentTimeMillis(),
)

/**
 * The cache that remembers nothing.
 *
 * The plugin's current behaviour: every remote reference is fetched when it is resolved. Chosen as
 * the default deliberately - a cache that is wrong about freshness is harder to explain than no
 * cache at all, and the source is written so that a real cache can be dropped in without any other
 * change.
 */
object NoopDocumentCache : DocumentCache {
    override fun find(documentUri: URI): CachedDocument? = null
    override fun store(documentUri: URI, entry: CachedDocument) = Unit
    override fun invalidate(documentUri: URI) = Unit
    override fun clear() = Unit
}

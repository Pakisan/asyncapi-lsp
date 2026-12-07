// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * Makes concurrent requests for the same document share one load.
 *
 * A specification that names the same catalog from thirty channels asks for the same document
 * thirty times, and without this it would fetch it thirty times - the previous implementation did
 * exactly that. Here the first request starts the work and the other twenty nine wait for its
 * result.
 *
 * ### Why the shared work runs in its own scope
 *
 * The load runs in [scope], not in the coroutine of whichever caller happened to arrive first.
 * That matters because callers come and go independently: a user collapsing a tree node cancels
 * that node's resolution, and if the shared work belonged to it, every other node waiting on the
 * same document would fail with it. Running in a scope that outlives any single caller means a
 * cancelled caller simply stops waiting.
 *
 * [scope] should therefore be a long lived one - the project's - rather than a per panel scope.
 *
 * ### Relationship to caching
 *
 * Coalescing and caching solve neighbouring problems and neither replaces the other: coalescing
 * collapses requests that overlap *in time*, a cache answers requests separated in time. This
 * class is unaffected by which [com.asyncapi.lsp.reference.cache.DocumentCache] is in use,
 * because the cache lives inside the source, below it.
 *
 * @param delegate does the actual loading
 * @param scope where shared loads run
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
class CoalescingDocumentLoader(
    private val delegate: DocumentLoader,
    private val scope: CoroutineScope,
) : DocumentLoader {

    /**
     * The loads currently under way, by document URI.
     *
     * `putIfAbsent` is what makes "look for a load and start one if there is none" a single
     * indivisible step: two callers arriving at the same moment cannot both decide they are the
     * first, and no lock has to be held across the load itself.
     */
    private val inFlight = ConcurrentHashMap<URI, CompletableDeferred<DocumentLoadOutcome>>()

    override suspend fun load(documentUri: URI, reference: ReferenceUri): DocumentLoadOutcome {
        val sharedLoad = CompletableDeferred<DocumentLoadOutcome>()
        val loadAlreadyUnderWay = inFlight.putIfAbsent(documentUri, sharedLoad)
        if (loadAlreadyUnderWay != null) return loadAlreadyUnderWay.await()

        val loadJob = scope.launch {
            try {
                sharedLoad.complete(delegate.load(documentUri, reference))
            } catch (failure: Throwable) {
                sharedLoad.completeExceptionally(failure)
                throw failure
            } finally {
                // Removed as soon as the load finishes, so the next reference to this document
                // starts a fresh one rather than waiting on a deferred that is already done.
                inFlight.remove(documentUri, sharedLoad)
            }
        }

        // Covers the one case the block above cannot: a scope that was already cancelled, where
        // the coroutine body never runs at all and would otherwise leave every waiter hanging.
        loadJob.invokeOnCompletion { cause ->
            if (cause != null) {
                sharedLoad.completeExceptionally(cause)
                inFlight.remove(documentUri, sharedLoad)
            }
        }

        return sharedLoad.await()
    }
}

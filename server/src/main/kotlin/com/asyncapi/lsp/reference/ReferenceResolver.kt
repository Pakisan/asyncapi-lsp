// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference

/**
 * Turns one `$ref` into one [ReferenceResolution].
 *
 * The entry point of the reference machinery, and deliberately the whole of its public surface:
 * everything else in this package exists to answer this one call.
 *
 * ### One reference, one hop
 *
 * A call resolves the reference it was given and nothing further. If the content that comes back
 * contains references of its own, they are *not* followed - they become new references, resolved
 * when something asks for them. This is the single most important property of the design:
 *
 * - opening a document costs nothing, because no reference is resolved until it is looked at;
 * - a reference into a large remote catalog does not drag the catalog's own references with it;
 * - a chain of references is walked at the pace the reader walks it.
 *
 * The previous implementation resolved the entire transitive closure of every reference, to a depth
 * of twenty, on every tree build - and then discarded everything but the first level.
 *
 * ### Nothing here validates
 *
 * A resolved reference is content, not a verdict on that content. Validation runs afterwards, on
 * [ResolvedContent], and reports separately: a document can resolve perfectly and still be invalid,
 * and those are two different things for the user to see.
 *
 * ### Threading
 *
 * `resolve` suspends and does its work off the event dispatch thread. It never touches UI state,
 * and its result is an immutable value, so the caller is free to hand it to the EDT.
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
interface ReferenceResolver {

    /**
     * Resolves [rawReference] as written in the document described by [origin].
     *
     * Never throws for an outcome that is about the reference: those come back as
     * [ReferenceResolution.Failed] carrying a [ReferenceError]. Cancellation is the exception -
     * it propagates, because a cancelled resolution has no result to report.
     *
     * @param rawReference the reference text exactly as it appears in the document
     * @param origin which document the reference was written in, and how that document was reached
     */
    suspend fun resolve(rawReference: String, origin: ResolutionOrigin): ReferenceResolution
}

// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference

import java.net.URI

/**
 * The state of one reference, and the only thing a consumer of the reference machinery has to
 * understand.
 *
 * A reference moves through these states in one direction, and every transition is caused by
 * something nameable:
 *
 * ```
 *                                  nothing has been asked for yet
 *                                            Pending
 *                                               |  someone asked for this reference
 *                                               v
 *                                           Resolving
 *                              /                |                    \
 *      remote host has no      |                | loaded and read     | loading or reading failed
 *      decision recorded       v                v                     v
 *                    AwaitingAccessDecision   Resolved              Failed
 *                              |
 *                              | user allows the host -> Resolving -> Resolved / Failed
 *                              | user denies the host -> Failed(HostNotAllowed)
 * ```
 *
 * [AwaitingAccessDecision] is a state and not an error on purpose. Nothing has failed there and
 * nothing has been attempted - no request has left the IDE - so presenting it as a failure would
 * both misdescribe it and leave the user with no way forward. As a state it can carry its own
 * panel with *Allow* and *Deny*, and the decision resumes resolution from where it stopped.
 *
 * ### Threading
 *
 * A resolution is an immutable value. It is produced on a background thread and handed to the EDT
 * to be stored on a tree node and rendered; nothing about it needs synchronisation beyond the
 * single reference that holds the current value.
 *
 * ### Adding a state
 *
 * States are the vocabulary the whole UI speaks, so a new one is a real change: because this is a
 * sealed interface, the compiler lists every renderer and every consumer that has to decide what
 * the new state looks like. That is deliberate - a state no one renders is a node that silently
 * shows nothing.
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
sealed interface ReferenceResolution {

    /** The reference this resolution is about. */
    val reference: ReferenceUri

    /**
     * Nothing has been asked for yet.
     *
     * The starting state of every reference node. Resolution is triggered by the user reaching the
     * node - expanding or selecting it - rather than by the document being opened, so a
     * specification with a hundred remote references costs nothing to open.
     */
    data class Pending(
        override val reference: ReferenceUri,
    ) : ReferenceResolution

    /**
     * The reference is being loaded right now.
     *
     * Exists so the tree can show a spinner and, more importantly, so that a second request for
     * the same node can see that the work is already under way and not start it again.
     */
    data class Resolving(
        override val reference: ReferenceUri,
    ) : ReferenceResolution

    /**
     * The reference names a host that has neither been allowed nor denied, and resolution has
     * stopped before making any request.
     *
     * @property host the host the user is being asked about, and the host a decision will be
     *           recorded for - the decision is per host, not per reference, so allowing
     *           `mycatalog.lo` once covers every reference into that catalog
     * @property url the full URL that would be fetched, so the user can see exactly what they are
     *           agreeing to before agreeing to it
     */
    data class AwaitingAccessDecision(
        override val reference: ReferenceUri,
        val host: String,
        val url: URI,
    ) : ReferenceResolution

    /**
     * The reference was loaded and read.
     *
     * @property content what the reference names: the fragment it addressed, or the whole document
     *           when it addressed no fragment. This is what a panel renders and what a validator is
     *           given
     * @property document the whole document the content came from. The same value as [content] for
     *           a reference to a whole document.
     *
     *           Carried separately because a reference written *inside* this content is resolved
     *           against the document's root and not against the fragment: a `#/definitions/address`
     *           inside `messages.yaml` means the root of `messages.yaml`, whichever fragment of it
     *           the outer reference happened to select. [ResolutionOrigin.descendInto] takes this
     *           value for exactly that reason
     */
    data class Resolved(
        override val reference: ReferenceUri,
        val content: ResolvedContent,
        val document: ResolvedContent,
        /** Where the chain finally landed: document URI and JSON pointer. LSP addition. */
        val target: ReferenceIdentity? = null,
        /** Every hop followed, first to last (the last one equals [target]). LSP addition. */
        val hops: List<ReferenceIdentity> = emptyList(),
    ) : ReferenceResolution

    /** The reference could not be resolved; [error] says why, in a form the UI can act on. */
    data class Failed(
        override val reference: ReferenceUri,
        val error: ReferenceError,
    ) : ReferenceResolution

    /** `true` while this reference is neither finished nor waiting for the user. */
    val inProgress: Boolean get() = this is Resolving

    /** `true` once this reference will not change again without being explicitly retried. */
    val settled: Boolean get() = this is Resolved || this is Failed
}

// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference.policy

/**
 * The decision recorded for one host.
 *
 * There are deliberately only two values, and the *absence* of a value is the third, meaningful
 * state: a host nobody has decided about yet is not the same as a denied one. That difference is
 * what produces
 * [com.asyncapi.lsp.reference.ReferenceResolution.AwaitingAccessDecision] instead of a
 * failure, and it is why [RemoteAccessPolicy.decisionFor] answers a nullable value rather than
 * defaulting to [DENIED].
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
enum class RemoteHostAccess {

    /** References to this host may be fetched, without asking again. */
    ALLOWED,

    /** References to this host must not be fetched; they fail immediately, without a request. */
    DENIED,
}

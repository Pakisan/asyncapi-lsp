// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference.policy

/**
 * Decides which hosts a document is allowed to make this IDE talk to.
 *
 * ### Why this exists
 *
 * A specification is a document, and opening a document should not cause network traffic the
 * reader did not ask for. A `$ref` naming any URL would otherwise be enough to make the IDE issue
 * a request to it - to an internal address, to a link local metadata endpoint, or to a server that
 * simply logs who opened the file. Nothing is fetched until the host is known to be acceptable.
 *
 * ### How a host becomes known
 *
 * Resolution stops at [com.asyncapi.lsp.reference.ReferenceResolution.AwaitingAccessDecision]
 * for a host with no decision, *before* any request is made. The user answers once, in the panel of
 * the reference that raised the question, and the answer is recorded here for the whole host - so
 * allowing `mycatalog.lo` covers every reference into that catalog, and denying it covers them all
 * too. Recorded answers are listed and can be changed in the plugin settings.
 *
 * ### Implementations
 *
 * The plugin's implementation stores decisions in the project settings; see
 * `com.asyncapi.lsp.reference.idea.SettingsRemoteAccessPolicy`. Keeping the interface here,
 * free of any IDE type, is what lets the resolver be used outside an IDE - and lets tests decide
 * without settings.
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
interface RemoteAccessPolicy {

    /**
     * The decision recorded for [host], or `null` when there is none and the user has to be asked.
     *
     * @param host the host of the URL that would be fetched, lowercase
     */
    fun decisionFor(host: String): RemoteHostAccess?

    /** Records that [host] may be fetched from, now and in future. */
    fun allow(host: String)

    /** Records that [host] must not be fetched from, now and in future. */
    fun deny(host: String)

    /** Forgets any decision about [host], so the next reference to it asks again. */
    fun forget(host: String)

    /** Every host a decision has been recorded for, for the settings UI to list. */
    fun decisions(): Map<String, RemoteHostAccess>
}

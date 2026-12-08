// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference

import java.net.URI

/**
 * Where a reference was written, and how it got there.
 *
 * A reference cannot be resolved on its own: `./messages.yaml` means nothing until it is known
 * which document contains it, and `#/components/messages/myMessage` means nothing until that
 * document's content is at hand. The origin carries both, plus the path of references already
 * followed to arrive here - which is what makes cycles and runaway depth detectable.
 *
 * ### One origin per document, not per reference
 *
 * [baseDocument] is a [Lazy], and that is the point: every local reference in a document reads the
 * same parsed tree instead of re-parsing the document text once per reference. The previous
 * implementation re-parsed the whole specification for every `#/...` it resolved, which is
 * quadratic in the number of references and was the main cost of opening a large document.
 *
 * ### Descending
 *
 * When a reference resolves, the content it produced becomes the base document for any reference
 * written *inside* it - see [descendInto]. This is what makes a relative path inside a referenced
 * file resolve next to that file rather than next to the document the user opened.
 *
 * @property baseUri absolute URI of the document that contains the reference. `file:` for a
 *           document on disk, `http`/`https` for one that was downloaded
 * @property baseDocument the content of that document, parsed at most once, and only if some local
 *           reference actually needs it
 * @property chain the references already followed to reach this document, oldest first. Empty for
 *           the document the user opened
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
class ResolutionOrigin(
    val baseUri: URI,
    val baseDocument: Lazy<ResolvedContent>,
    val chain: List<ReferenceIdentity> = emptyList(),
) {

    /** How many references were followed to reach this document. Zero for the opened document. */
    val depth: Int get() = chain.size

    /**
     * `true` when [identity] is already on the path that led here, which means following it again
     * would loop forever.
     *
     * Comparing identities rather than reference text is what makes this correct: the same element
     * reached through two differently written references is one element, and two identically
     * written relative references in two different directories are two elements.
     */
    fun leadsBackTo(identity: ReferenceIdentity): Boolean = identity in chain

    /**
     * The origin for references written inside the document that [identity] led to.
     *
     * The referenced document becomes the new base - both for relative paths, which are now
     * relative to it, and for local `#/...` references, which now address it rather than the
     * document the user opened.
     *
     * [referencedDocument] must be the **whole** referenced document, even when the reference only
     * addressed a fragment of it. A `#/definitions/address` written inside `messages.yaml`
     * addresses the root of `messages.yaml`, not the fragment the outer reference happened to
     * select - narrowing the base here would silently resolve such references against the wrong
     * root.
     *
     * ### The base comes from the document, not from the identity
     *
     * The two are the same document in the ordinary case, and differ when a reference turned out to
     * name another reference: `components.json#/myServers/kafka` may hold
     * `{"$ref": "servers/apache-kafka.yaml"}`, and the identity still says `components.json` while
     * the document that was finally read is `apache-kafka.yaml`. A relative path written *in that
     * file* is relative to *that file*, so the base has to follow the document. The identity is
     * still what goes into [chain], because that is the step that was actually taken and the one a
     * cycle would come back to.
     */
    fun descendInto(identity: ReferenceIdentity, referencedDocument: ResolvedContent): ResolutionOrigin =
        ResolutionOrigin(
            baseUri = referencedDocument.uri,
            baseDocument = lazyOf(referencedDocument),
            chain = chain + identity,
        )

    override fun toString(): String = "ResolutionOrigin(baseUri=$baseUri, depth=$depth)"
}

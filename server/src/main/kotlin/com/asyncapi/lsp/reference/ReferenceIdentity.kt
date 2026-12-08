// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference

import java.net.URI

/**
 * What makes two references *the same reference*, regardless of how they were written.
 *
 * `../shared/messages.yaml#/myMessage` written in `/opt/schemas/main.yaml` and
 * `/opt/shared/messages.yaml#/myMessage` written anywhere else name the same element. Reducing
 * both to one value is what lets the resolver do three things it otherwise could not:
 *
 * - **detect cycles**, by asking whether this identity already appears in the chain of references
 *   that led here. Comparing the raw text instead would miss a cycle written two different ways,
 *   and would falsely report one for two same-looking relative paths in different directories;
 * - **collapse duplicate work**, by keeping one in-flight resolution per identity, so a document
 *   naming the same message from twenty channels loads it once;
 * - **cache**, using the identity as the key.
 *
 * @property documentUri absolute, normalised URI of the document the reference names
 * @property pointer the fragment, or an empty string when the reference names the whole document.
 *                   Kept as text rather than as a parsed path because it is only ever compared,
 *                   never walked
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
data class ReferenceIdentity(
    val documentUri: URI,
    val pointer: String,
) {

    /**
     * The identity in `$ref` form, for error messages - in particular for printing the chain of a
     * circular reference in the order the documents actually lead into each other.
     */
    override fun toString(): String = if (pointer.isEmpty()) "$documentUri" else "$documentUri#$pointer"

    companion object {

        /**
         * Reduces a reference, as written in a document living at [baseUri], to its identity.
         *
         * @throws ReferenceUriSyntaxException when the reference names a location that cannot be
         *         turned into a URI
         */
        fun of(baseUri: URI, reference: ReferenceUri): ReferenceIdentity = ReferenceIdentity(
            documentUri = ReferenceLocations.documentUriOf(baseUri, reference),
            pointer = reference.fragment.orEmpty(),
        )
    }
}

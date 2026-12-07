// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference.fragment

import com.asyncapi.lsp.reference.ReferenceUri
import com.asyncapi.lsp.reference.ResolvedContent
import com.asyncapi.lsp.reference.format.DocumentCodec
import com.asyncapi.lsp.reference.format.DocumentFormat

/**
 * Narrows a resolved document to the element a reference addressed.
 *
 * The other half of reference resolution: a
 * [com.asyncapi.lsp.reference.source.ContentSource] answers *which document*, an extractor
 * answers *which part of it*. Keeping them apart is what lets `#/components/messages/myMessage`
 * mean the same thing whether the document came from disk, from a server, or was the open editor
 * itself.
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
interface FragmentExtractor {

    /**
     * Narrows [document] to the fragment named by [reference].
     *
     * Only called when the reference actually carries a fragment; a reference to a whole document
     * never reaches an extractor.
     *
     * @param document the **whole** referenced document, already parsed. It is shared with every
     *        other reference into the same document, so implementations must not modify it
     * @param reference the reference whose fragment is being addressed
     * @param codec the codec of that document, used to write the extracted fragment back to text
     *        so it reads like the document it came from
     */
    fun extract(
        document: ResolvedContent,
        reference: ReferenceUri,
        codec: DocumentCodec,
    ): FragmentExtraction

    companion object {

        /**
         * The extractor for a format.
         *
         * Driven entirely by [DocumentFormat.addressableByPointer], so a format that gains a JSON
         * shape later gains fragment support by flipping that flag - there is no second list of
         * formats to keep in step with the first.
         *
         * A format that needs a *different* way of addressing fragments - XPath into XML, say -
         * would be the one reason to replace this with a per-format lookup.
         */
        fun forFormat(format: DocumentFormat): FragmentExtractor =
            if (format.addressableByPointer) JsonPointerFragmentExtractor else NoFragmentExtractor
    }
}

// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference.fragment

import com.asyncapi.lsp.reference.ReferenceError
import com.asyncapi.lsp.reference.ReferenceUri
import com.asyncapi.lsp.reference.ResolvedContent
import com.asyncapi.lsp.reference.format.DocumentCodec

/**
 * The extractor for formats that have no way to address an element inside them - XML, XSD, and
 * anything that could not be identified.
 *
 * It always fails, and that is the useful behaviour: the alternative would be to quietly resolve
 * the whole document instead of the fragment that was asked for, which looks like success and is
 * not. The error names the document and the format, so the reader can see that the reference is
 * asking for something the format cannot give, and that dropping the fragment would work.
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
object NoFragmentExtractor : FragmentExtractor {

    override fun extract(
        document: ResolvedContent,
        reference: ReferenceUri,
        codec: DocumentCodec,
    ): FragmentExtraction = FragmentExtraction.Failed(
        ReferenceError.FragmentNotSupported(
            uri = document.uri,
            format = document.format,
            pointer = reference.fragment.orEmpty(),
        ),
    )
}

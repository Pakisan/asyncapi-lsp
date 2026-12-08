// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference.fragment

import com.asyncapi.lsp.documentpath.DocumentPath
import com.asyncapi.lsp.reference.ReferenceError
import com.asyncapi.lsp.reference.ResolvedContent

/**
 * What addressing a fragment inside a resolved document produced.
 *
 * Like [com.asyncapi.lsp.reference.source.SourceLoadResult], failure is a value: a pointer
 * that does not match is an ordinary outcome the UI has to explain, not an exceptional one.
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
sealed interface FragmentExtraction {

    /**
     * The fragment was found.
     *
     * [content] is the document narrowed to the fragment: its text is the fragment re-serialised
     * in the document's own format, and its tree is the corresponding subtree.
     */
    data class Extracted(val content: ResolvedContent) : FragmentExtraction

    /**
     * The path ran into a reference before it ran out of steps, and the search has to continue in
     * whatever that reference names.
     *
     * `#/myServers/kafka` where `myServers` is `{"$ref": "./servers.json"}` stops here after one
     * step: `kafka` is not missing, it is simply not in this document. Reporting that as a failure
     * would describe how the catalog stores its entries instead of answering what was asked.
     *
     * Extraction stops rather than following the reference itself, because following it means
     * reaching another document - which is the resolver's work, and where cycle detection, the
     * depth limit and the remote access policy live.
     *
     * @property reference the reference met along the path, exactly as the document wrote it
     * @property remainingPath the steps not yet taken, to be applied to whatever [reference] names
     */
    data class CrossesReference(
        val reference: String,
        val remainingPath: DocumentPath,
    ) : FragmentExtraction

    /** The fragment could not be addressed; [error] says why. */
    data class Failed(val error: ReferenceError) : FragmentExtraction
}

// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference.fragment

import com.asyncapi.lsp.documentpath.DocumentPath
import com.asyncapi.lsp.documentpath.PathSegment
import com.asyncapi.lsp.reference.JsonReferences
import com.asyncapi.lsp.reference.ReferenceError
import com.asyncapi.lsp.reference.ReferenceUri
import com.asyncapi.lsp.reference.ResolvedContent
import com.asyncapi.lsp.reference.format.DocumentCodec
import com.fasterxml.jackson.databind.JsonNode

/**
 * Addresses a fragment written as a JSON Pointer, inside a document that has a JSON shape.
 *
 * ### Why the pointer is walked rather than handed to Jackson
 *
 * `JsonNode.at(pointer)` would find the same node in one call, but it can only report that the
 * pointer missed - not where it missed, nor what was there instead. Walking one step at a time
 * costs nothing and produces the two pieces of information that make a failed reference fixable:
 * how far the pointer matched, and what the document offers at that point. "There is no
 * `myMessage` in `#/components/messages`, but there is `myMessages`" is a message the reader can
 * act on; "reference not found" is not.
 *
 * ### Objects, arrays and steps that look like numbers
 *
 * A JSON Pointer step made only of digits means an array index, and
 * [com.asyncapi.lsp.documentpath.DocumentPath.ofJsonPointer] reads it as one. That is the
 * right reading for an array and the wrong one for an object whose key happens to be `0` - which
 * these specifications really do contain, since a channel or a server may be named anything. Both
 * readings are therefore tried, the one matching the node actually found taking precedence, so
 * neither shape of document is left unresolvable.
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
object JsonPointerFragmentExtractor : FragmentExtractor {

    override fun extract(
        document: ResolvedContent,
        reference: ReferenceUri,
        codec: DocumentCodec,
    ): FragmentExtraction {
        val pointer = reference.fragment.orEmpty()
        val segments = reference.fragmentPath?.segments.orEmpty()

        // A format that parses always has a tree; this guards the case of a codec that changed its
        // mind about parsing without its format's `addressableByPointer` being updated with it.
        val root = document.tree
            ?: return FragmentExtraction.Failed(
                ReferenceError.FragmentNotSupported(document.uri, document.format, pointer),
            )

        var currentNode: JsonNode = root
        val walkedSegments = mutableListOf<PathSegment>()

        for ((position, segment) in segments.withIndex()) {
            // Every value along the path may be a reference rather than the thing itself. Where it
            // is one, the rest of the path belongs to the document that reference names, and the
            // walk stops here for the resolver to continue it there. Checked before the step is
            // taken, so a document whose very root is a reference is handled too.
            JsonReferences.writtenIn(currentNode)?.let { referenceMetOnTheWay ->
                return FragmentExtraction.CrossesReference(
                    reference = referenceMetOnTheWay,
                    remainingPath = DocumentPath(segments.drop(position)),
                )
            }

            val childNode = childOf(currentNode, segment)
                ?: return FragmentExtraction.Failed(
                    ReferenceError.FragmentNotFound(
                        uri = document.uri,
                        pointer = pointer,
                        resolvedUpTo = DocumentPath(walkedSegments).asJsonPointer(),
                        availableKeys = keysOf(currentNode),
                    ),
                )

            currentNode = childNode
            walkedSegments += segment
        }

        return FragmentExtraction.Extracted(
            document.copy(
                text = codec.write(currentNode),
                tree = currentNode,
            ),
        )
    }

    /**
     * One step down the tree, or `null` when the step does not match.
     *
     * An index step is tried as an array position first and as an object key second, because the
     * position is what the JSON Pointer specification means and the key is what a document with
     * numeric names needs.
     */
    private fun childOf(node: JsonNode, segment: PathSegment): JsonNode? = when (segment) {
        is PathSegment.Field -> node.get(segment.name)
        is PathSegment.Index -> node.get(segment.index) ?: node.get(segment.index.toString())
    }

    /**
     * What the document offers at the point the pointer stopped matching, so the message can name
     * the alternatives.
     *
     * Only object keys are listed. Reporting the length of an array instead would be possible, but
     * a list of indices is not the kind of hint that helps anyone.
     */
    private fun keysOf(node: JsonNode): List<String> =
        if (node.isObject) node.fieldNames().asSequence().toList() else emptyList()
}

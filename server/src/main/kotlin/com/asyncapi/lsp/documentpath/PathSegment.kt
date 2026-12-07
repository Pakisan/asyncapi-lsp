// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.documentpath

/**
 * A single step of a [DocumentPath].
 *
 * The distinction between a field and an index is made **once, while the path is
 * built or parsed** - never guessed later against the document. That is what makes
 * `$.statusCodes.200` (the field literally named `200`) and `$.tags[0]` (the first
 * element of an array) two different, unambiguous things.
 *
 * @since 4.11.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
sealed interface PathSegment {

    /**
     * A named entry of an object / mapping.
     *
     * [name] holds the key exactly as it appears in the document, without any
     * quoting that the path expression may have needed to express it.
     */
    data class Field(val name: String) : PathSegment {
        override fun toString(): String = name
    }

    /**
     * A positional element of an array / sequence, zero based.
     */
    data class Index(val index: Int) : PathSegment {
        override fun toString(): String = "[$index]"
    }
}

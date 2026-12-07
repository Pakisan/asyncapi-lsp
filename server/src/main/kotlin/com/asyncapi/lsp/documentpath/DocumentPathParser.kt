// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.documentpath

/**
 * Single use scanner turning a simplified JSON Path expression into [PathSegment]s.
 *
 * The grammar it implements is documented on [DocumentPath], and the character
 * level rules it shares with the renderer live in [PathSyntax]. The scanner walks
 * the expression once, left to right, and reports the exact position of anything
 * it cannot read as a [DocumentPathSyntaxException].
 *
 * Not thread safe and not reusable by design - it holds the read position of one
 * parse. Create one per expression, as [DocumentPath.parse] does.
 *
 * @since 4.11.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
internal class DocumentPathParser(private val expression: String) {

    private var position: Int = 0

    /**
     * Reads the whole expression.
     *
     * The flow is: consume the optional `$`, accept a first step written without
     * its leading dot, then repeatedly read either a `.field` step or a bracket
     * step until the expression is exhausted.
     */
    fun parse(): DocumentPath {
        val segments = mutableListOf<PathSegment>()

        skipLeadingRootMarker()

        // A first step written without its dot ("info.title") is accepted so that
        // paths typed by hand or copied out of logs still parse.
        if (hasMore() && PathSyntax.isUnquotedFieldCharacter(current())) {
            segments += PathSegment.Field(readUnquotedFieldName())
        }

        while (hasMore()) {
            when (current()) {
                PathSyntax.FIELD_SEPARATOR -> {
                    position++
                    segments += PathSegment.Field(readUnquotedFieldName())
                }
                PathSyntax.BRACKET_OPEN -> segments += readBracketSegment()
                else -> fail(
                    "Expected '${PathSyntax.FIELD_SEPARATOR}' or '${PathSyntax.BRACKET_OPEN}' " +
                        "but found '${current()}'",
                )
            }
        }

        return DocumentPath(segments)
    }

    /**
     * Consumes the optional `$` that a canonical expression starts with.
     *
     * A `$` is also a legal character inside a field name, so it only counts as the
     * root marker when it opens the expression and is followed by a step separator
     * or by nothing at all.
     */
    private fun skipLeadingRootMarker() {
        if (!hasMore() || current() != PathSyntax.ROOT_MARKER) return

        val next = expression.getOrNull(position + 1)
        if (next == null || next == PathSyntax.FIELD_SEPARATOR || next == PathSyntax.BRACKET_OPEN) {
            position++
        }
    }

    /**
     * Reads a plain `.name` step, rejecting the characters the grammar reserves for
     * its own syntax and pointing the caller at the bracket form instead.
     */
    private fun readUnquotedFieldName(): String {
        val start = position
        while (hasMore() && PathSyntax.isUnquotedFieldCharacter(current())) position++

        if (position == start) {
            fail(
                "Expected a field name but found ${describeCurrent()}. Field names containing " +
                    "'.', '[', ']', quotes or spaces must be written as ['name']",
            )
        }
        return expression.substring(start, position)
    }

    /**
     * Reads a bracket step, which is either an array index (`[0]`) or a quoted
     * field name (`['user.signed.up']`).
     */
    private fun readBracketSegment(): PathSegment {
        val bracketPosition = position
        position++ // consume '['

        if (!hasMore()) fail("Unterminated '${PathSyntax.BRACKET_OPEN}' opened at position $bracketPosition")

        val segment = if (current() == PathSyntax.QUOTE) readQuotedFieldName() else readArrayIndex()

        if (!hasMore() || current() != PathSyntax.BRACKET_CLOSE) {
            fail(
                "Expected '${PathSyntax.BRACKET_CLOSE}' closing the " +
                    "'${PathSyntax.BRACKET_OPEN}' opened at position $bracketPosition",
            )
        }
        position++ // consume ']'

        return segment
    }

    private fun readQuotedFieldName(): PathSegment.Field {
        val quotePosition = position
        position++ // consume the opening quote

        val fieldName = StringBuilder()
        while (hasMore() && current() != PathSyntax.QUOTE) {
            if (current() == PathSyntax.ESCAPE) {
                position++
                if (!hasMore()) fail("Unterminated escape sequence")
            }
            fieldName.append(current())
            position++
        }

        if (!hasMore()) fail("Unterminated quoted field name opened at position $quotePosition")
        position++ // consume the closing quote

        return PathSegment.Field(fieldName.toString())
    }

    private fun readArrayIndex(): PathSegment.Index {
        val start = position
        while (hasMore() && current().isDigit()) position++

        if (position == start) {
            fail("Expected an array index or a quoted field name but found ${describeCurrent()}")
        }

        val digits = expression.substring(start, position)
        val index = digits.toIntOrNull() ?: fail("Array index $digits is too large")
        return PathSegment.Index(index)
    }

    private fun hasMore(): Boolean = position < expression.length

    private fun current(): Char = expression[position]

    private fun describeCurrent(): String =
        if (hasMore()) "'${current()}'" else "the end of the expression"

    private fun fail(problem: String): Nothing =
        throw DocumentPathSyntaxException(expression, position, problem)
}

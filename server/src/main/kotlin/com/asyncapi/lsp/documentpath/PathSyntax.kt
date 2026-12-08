// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.documentpath

/**
 * The character level rules shared by the path parser and the path renderer.
 *
 * Keeping them in one place is what guarantees that
 * `DocumentPath.parse(path.expression()) == path` for every path: the renderer
 * quotes exactly the names that the parser would otherwise refuse to read back.
 *
 * @since 4.11.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
internal object PathSyntax {

    const val ROOT_MARKER = '$'
    const val FIELD_SEPARATOR = '.'
    const val BRACKET_OPEN = '['
    const val BRACKET_CLOSE = ']'
    const val QUOTE = '\''
    const val ESCAPE = '\\'

    /**
     * Characters a field name may use without being quoted.
     *
     * Deliberately covers the whole AsyncAPI channel address character set
     * (`^[a-zA-Z_][a-zA-Z0-9_\-./{}$]*$`) except the dot, which the grammar
     * reserves as the step separator.
     */
    fun isUnquotedFieldCharacter(character: Char): Boolean =
        character.isLetterOrDigit() ||
            character == '_' ||
            character == '-' ||
            character == '/' ||
            character == '{' ||
            character == '}' ||
            character == ROOT_MARKER

    /** `true` when [fieldName] can be written as `.name` instead of `['name']`. */
    fun canBeWrittenUnquoted(fieldName: String): Boolean =
        fieldName.isNotEmpty() && fieldName.all { isUnquotedFieldCharacter(it) }

    /** Escapes the characters that would otherwise end a quoted field name. */
    fun escapeQuotedFieldName(fieldName: String): String =
        fieldName.replace("\\", "\\\\").replace("'", "\\'")
}

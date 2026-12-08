// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.documentpath

/**
 * Thrown by [DocumentPath.parse] when an expression does not follow the simplified
 * JSON Path grammar.
 *
 * Carries the offending expression and the character position at which parsing
 * stopped, so that the message can point at the exact problem instead of stating
 * that "the path is invalid".
 *
 * @since 4.11.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
class DocumentPathSyntaxException(
    val expression: String,
    val position: Int,
    val problem: String,
) : IllegalArgumentException("$problem at position $position of \"$expression\"")

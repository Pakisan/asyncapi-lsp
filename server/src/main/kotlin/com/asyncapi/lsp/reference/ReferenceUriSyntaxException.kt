// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference

/**
 * Raised by [ReferenceUri.parse] when a reference cannot be understood at all - it is empty, or it
 * names a scheme this plugin has no source for.
 *
 * This is deliberately the *only* exception the parsing step throws. Everything that can go wrong
 * later in the resolution chain - a missing file, an HTTP failure, an unreadable fragment - is
 * reported as a [ReferenceError] value rather than as an exception, because those outcomes are
 * expected and have to be rendered in the UI. A malformed reference, by contrast, means the
 * document itself is wrong and the reference never becomes a resolvable thing in the first place.
 *
 * Mirrors [com.asyncapi.lsp.documentpath.DocumentPathSyntaxException], which plays the
 * same role for document paths.
 *
 * @param rawReference the reference text exactly as it was written in the document
 * @param reason human readable explanation, shown to the user as-is
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
class ReferenceUriSyntaxException(
    val rawReference: String,
    val reason: String,
) : IllegalArgumentException("Malformed reference '$rawReference': $reason")

// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference

/**
 * The small set of lexical rules shared by reference parsing ([ReferenceUri]) and reference
 * resolution ([ReferenceLocations]).
 *
 * Both need to answer the same two questions - "does this location carry a URI scheme?" and "is
 * this an absolute filesystem path?" - and both would answer them slightly differently if each
 * kept its own copy of the rules. Disagreement between those two answers is exactly how a Windows
 * path ends up being treated as a URI whose scheme is its drive letter, so the rules live here and
 * nowhere else.
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
internal object ReferenceSyntax {

    /**
     * Matches the scheme of a URI (`https:`, `file:`, `ftp:`), capturing it without the colon.
     *
     * The scheme is required to be at least two characters long on purpose: that is what keeps a
     * Windows path such as `C:\schemas\message.yaml` from being read as a URI whose scheme is `C`.
     * RFC 3986 does allow single character schemes, but none of the schemes this plugin supports
     * is one character long, while Windows paths genuinely appear in specifications.
     */
    private val URI_SCHEME = Regex("^([A-Za-z][A-Za-z0-9+.\\-]+):")

    /** Matches an absolute Windows path such as `C:\schemas\message.yaml` or `C:/schemas/x.yaml`. */
    private val WINDOWS_ABSOLUTE_PATH = Regex("^[A-Za-z]:[\\\\/]")

    /**
     * The lowercase URI scheme of [location], or `null` when it carries none and is therefore a
     * filesystem path.
     */
    fun schemeOf(location: String): String? =
        if (isAbsoluteWindowsPath(location)) {
            null
        } else {
            URI_SCHEME.find(location)?.groupValues?.get(1)?.lowercase()
        }

    /** `true` for `/opt/schemas/message.yaml` and for `C:\schemas\message.yaml`. */
    fun isAbsoluteFilesystemPath(location: String): Boolean =
        location.startsWith('/') || isAbsoluteWindowsPath(location)

    private fun isAbsoluteWindowsPath(location: String): Boolean =
        WINDOWS_ABSOLUTE_PATH.containsMatchIn(location)
}

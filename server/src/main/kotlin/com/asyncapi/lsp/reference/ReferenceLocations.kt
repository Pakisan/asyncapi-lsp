// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference

import java.net.URI
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Turns the location half of a reference into the absolute URI of the document it names.
 *
 * This is the one place in the plugin that does URI arithmetic, and it exists because the same
 * question - "which document does `../shared/messages.yaml` mean?" - has a different answer
 * depending on where the document that contains the reference lives.
 *
 * ### Why the answer depends on the base document
 *
 * A reference is resolved against the document it was written in, as RFC 3986 requires. A relative
 * path inside a file on disk names another file on disk; the very same relative path inside a
 * document that was itself downloaded names another document on the same server:
 *
 * ```
 * base file:///opt/schemas/main.yaml   + ./messages.yaml -> file:///opt/schemas/messages.yaml
 * base https://mycatalog.lo/v1/main.yaml + ./messages.yaml -> https://mycatalog.lo/v1/messages.yaml
 * ```
 *
 * This is why [ReferenceKind] is not what picks the loader. The kind records how the reference was
 * *written*; the scheme of the URI produced here records where it actually *is*, and that is what
 * [com.asyncapi.lsp.reference.source.ContentSource] selection looks at.
 *
 * ### Filesystem paths versus URIs
 *
 * Paths that name a file are resolved through [Path] rather than through [URI.resolve], because
 * only [Path] gets platform details right: Windows drive letters and backslashes, redundant
 * separators, and the encoding of characters such as spaces when the result is finally turned back
 * into a `file:` URI. URI arithmetic is used only when the base document is itself a URL, where
 * [Path] would be meaningless.
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
object ReferenceLocations {

    private const val FILE_SCHEME = "file"

    /**
     * Answers which document a reference names, as an absolute, normalised URI.
     *
     * The chain of decisions, in order:
     *
     * 1. **A reference without a location names the base document itself.** Nothing is resolved -
     *    a `#/components/...` reference stays in the document it was written in.
     * 2. **A location that already carries a scheme is absolute.** `https://…` and `file:///…`
     *    name a document outright and are only normalised (`/a/./b/../c` becomes `/a/c`), so that
     *    two spellings of the same document produce the same URI and therefore the same cache and
     *    cycle detection key.
     * 3. **An absolute filesystem path is absolute too.** A POSIX path (`/opt/schemas/x.yaml`) or a
     *    Windows path (`C:\schemas\x.yaml`) names a file regardless of where the base document is.
     * 4. **Everything else is relative, and is resolved against the base document.** If the base
     *    document is a file, the relative path is resolved on the filesystem, next to that file.
     *    If the base document is a URL, the relative path is resolved as a URI, against that URL.
     *
     * @param baseUri absolute URI of the document that contains the reference
     * @param reference the parsed reference
     * @return the absolute URI of the document the reference names, normalised
     * @throws ReferenceUriSyntaxException when the location cannot be turned into a URI at all
     */
    fun documentUriOf(baseUri: URI, reference: ReferenceUri): URI {
        // Step 1: no location - the reference stays inside the base document.
        val location = reference.location ?: return baseUri.normalize()

        // Step 2: the location is already an absolute URI.
        if (ReferenceSyntax.schemeOf(location) != null) {
            return runCatching { URI(location).normalize() }
                .getOrElse {
                    throw ReferenceUriSyntaxException(
                        reference.raw,
                        "'$location' is not a valid URI: ${it.message}",
                    )
                }
        }

        // Step 3: the location is an absolute filesystem path.
        if (ReferenceSyntax.isAbsoluteFilesystemPath(location)) {
            return pathOf(reference, location).normalize().toUri()
        }

        // Step 4: the location is relative and is resolved against the base document.
        return if (FILE_SCHEME.equals(baseUri.scheme, ignoreCase = true)) {
            resolveNextToFile(baseUri, reference, location)
        } else {
            resolveAgainstUrl(baseUri, reference, location)
        }
    }

    /**
     * Resolves a relative location next to a document stored on the filesystem.
     *
     * `resolveSibling` is what expresses "next to the base document" - a reference is relative to
     * the *file* it was written in, so `./messages.yaml` inside `/opt/schemas/main.yaml` means
     * `/opt/schemas/messages.yaml` and not `/opt/schemas/main.yaml/messages.yaml`.
     */
    private fun resolveNextToFile(baseUri: URI, reference: ReferenceUri, location: String): URI {
        val baseFile = runCatching { Paths.get(baseUri) }
            .getOrElse {
                throw ReferenceUriSyntaxException(
                    reference.raw,
                    "the document holding this reference is not a readable file path ($baseUri)",
                )
            }

        return baseFile.resolveSibling(pathOf(reference, location)).normalize().toUri()
    }

    /**
     * Resolves a relative location against a document that was downloaded.
     *
     * The relative part is built through the multi-argument [URI] constructor rather than
     * [URI.create], because that constructor quotes the characters that are illegal in a URI - a
     * space in `./my messages.yaml` becomes `%20` instead of failing the whole reference.
     */
    private fun resolveAgainstUrl(baseUri: URI, reference: ReferenceUri, location: String): URI {
        val relativeUri = runCatching { URI(null, null, location, null) }
            .getOrElse {
                throw ReferenceUriSyntaxException(
                    reference.raw,
                    "'$location' cannot be resolved against $baseUri: ${it.message}",
                )
            }

        return baseUri.resolve(relativeUri).normalize()
    }

    /** Reads a location as a filesystem path, reporting an unusable path as a reference problem. */
    private fun pathOf(reference: ReferenceUri, location: String): Path =
        try {
            Paths.get(location)
        } catch (invalidPath: InvalidPathException) {
            throw ReferenceUriSyntaxException(
                reference.raw,
                "'$location' is not a valid file path: ${invalidPath.reason}",
            )
        }
}

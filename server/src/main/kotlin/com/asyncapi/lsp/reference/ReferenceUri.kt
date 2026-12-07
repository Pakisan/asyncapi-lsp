// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference

import com.asyncapi.lsp.documentpath.DocumentPath
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * A `$ref` after it has been read once and taken apart.
 *
 * A reference is written as a URI reference: an optional location, then an optional fragment
 * introduced by `#`. Both halves are optional independently, which is what produces the four
 * shapes a specification can contain:
 *
 * ```
 * #/components/messages/myMessage        location absent, fragment present  -> LOCAL
 * #                                      location absent, fragment absent   -> LOCAL, whole document
 * ../shared/messages.yaml                location present, fragment absent  -> FILE, whole document
 * ../shared/messages.yaml#/myMessage     location present, fragment present -> FILE, one element
 * https://mycatalog.lo/components.json#/messages/myMessage                  -> REMOTE, one element
 * ```
 *
 * Splitting the reference is done exactly once, here, and every later stage of the resolution
 * chain works from the parsed result. Nothing downstream calls `startsWith("http")` or
 * `substringBefore("#")` again - that duplication is what previously let the file, remote and
 * local strategies disagree about where a reference pointed.
 *
 * ### Location and fragment are independent concerns
 *
 * [location] answers *which document*, and is handed to a
 * [com.asyncapi.lsp.reference.source.ContentSource].
 * [fragment] answers *which element inside it*, and is handed to a
 * [com.asyncapi.lsp.reference.fragment.FragmentExtractor].
 * Keeping them apart is what lets a fragment be addressed the same way regardless of how the
 * document was loaded, and lets a format declare that it cannot address fragments at all
 * (XML and XSD do exactly that) without the loading side knowing anything about it.
 *
 * ### Immutability
 *
 * A parsed reference is an immutable value, safe to share between the EDT and background threads,
 * and safe to use as part of a cache or cycle detection key.
 *
 * @property raw the reference text exactly as written in the document, kept for error messages
 *               and for anything that has to show the user what they typed
 * @property kind which of the three sources will be asked to load this reference
 * @property location everything before the `#`, or `null` for a reference into the current
 *                    document. Never blank: an empty location is normalised to `null`
 * @property fragment everything after the first `#`, percent-decoded, or `null` when the
 *                    reference addresses the whole document. Never blank: `#` alone and a missing
 *                    fragment both mean "the document itself" and are normalised to `null`
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
data class ReferenceUri(
    val raw: String,
    val kind: ReferenceKind,
    val location: String?,
    val fragment: String?,
) {

    /**
     * The fragment read as a JSON Pointer, or `null` when the reference addresses a whole document.
     *
     * Delegates to [DocumentPath.ofJsonPointer], so the JSON Pointer escapes (`~0` for `~`, `~1`
     * for `/`) and the "a step made only of digits is an array index" convention are handled in the
     * one place the rest of the plugin already uses for them.
     *
     * Only meaningful for formats that have a JSON shape. A format that cannot address fragments
     * reports that through its
     * [com.asyncapi.lsp.reference.fragment.FragmentExtractor]; this property does not know
     * about formats and always parses the pointer.
     */
    val fragmentPath: DocumentPath? = fragment?.let { DocumentPath.ofJsonPointer(it) }

    /** `true` when this reference addresses one element rather than a whole document. */
    val addressesFragment: Boolean get() = fragment != null

    /**
     * This reference, followed by a further path into whatever it names.
     *
     * Used when a path runs into a reference before it runs out of steps: `#/myServers/kafka`
     * meeting `{"$ref": "./servers.json"}` at `myServers` becomes `./servers.json#/kafka`, which is
     * one ordinary reference again and goes through the whole resolution chain - relative
     * resolution, cycle detection, the access policy - with nothing special about it.
     *
     * Built as a value rather than as text to be parsed again, so that a fragment already decoded
     * once is not decoded a second time.
     *
     * @param path the steps still to take, or the root path to change nothing
     */
    fun followedBy(path: DocumentPath): ReferenceUri {
        if (path.isRoot) return this

        val combinedFragment = fragment.orEmpty() + path.asJsonPointer()

        return copy(
            raw = location.orEmpty() + FRAGMENT_SEPARATOR + combinedFragment,
            fragment = combinedFragment,
        )
    }

    /** Short text for tree labels and tooltips: the reference as the author wrote it. */
    override fun toString(): String = raw

    companion object {

        private const val FRAGMENT_SEPARATOR = '#'

        private const val HTTP_SCHEME = "http"
        private const val HTTPS_SCHEME = "https"
        private const val FILE_SCHEME = "file"

        /**
         * Reads a reference written in a document.
         *
         * The chain of decisions, in order:
         *
         * 1. **Reject the unusable.** A blank reference is not a reference; there is nothing to
         *    resolve and nothing useful to show, so it fails here rather than producing an empty
         *    file lookup later.
         * 2. **Split at the first `#`.** Only the first one separates location from fragment; any
         *    further `#` belongs to the fragment. Both halves are normalised so that "empty" and
         *    "absent" become the same thing (`null`), which removes the "is it `""` or is it
         *    `null`?" question from every later stage.
         * 3. **Decide the kind from the location.** No location means the reference stays inside
         *    the current document. A location carrying a supported scheme decides the kind
         *    directly. Anything else is a filesystem path - including bare names such as
         *    `message.avsc`, which have no slash and no scheme, and which the previous
         *    implementation refused to recognise at all.
         * 4. **Reject unsupported schemes.** A scheme this plugin has no source for (`ftp:`,
         *    `mailto:`) fails here, with the scheme named, rather than being silently treated as a
         *    relative filename that will later be reported as a missing file.
         * 5. **Percent-decode the fragment.** A reference is a URI reference, so its fragment may
         *    carry percent escapes (`#/messages/my%20message`). Decoding happens before the
         *    fragment is read as a JSON Pointer, which is the order RFC 3986 and RFC 6901 require.
         *
         * To support a new scheme, add it to the `when` in step 3 together with a
         * [com.asyncapi.lsp.reference.source.ContentSource] that declares it in
         * `supports`; nothing else in the chain needs to change.
         *
         * @param rawReference the reference text as written in the document
         * @return the parsed reference, ready to be handed to a source and a fragment extractor
         * @throws ReferenceUriSyntaxException when the reference is blank or names an
         *         unsupported scheme
         */
        fun parse(rawReference: String): ReferenceUri {
            val trimmedReference = rawReference.trim()

            // Step 1: reject the unusable.
            if (trimmedReference.isEmpty()) {
                throw ReferenceUriSyntaxException(rawReference, "reference is empty")
            }

            // Step 2: split at the first '#', normalising both halves to null when empty.
            val separatorIndex = trimmedReference.indexOf(FRAGMENT_SEPARATOR)
            val location: String?
            val rawFragment: String?
            if (separatorIndex < 0) {
                location = trimmedReference
                rawFragment = null
            } else {
                location = trimmedReference.substring(0, separatorIndex).ifEmpty { null }
                rawFragment = trimmedReference.substring(separatorIndex + 1).ifEmpty { null }
            }

            // Steps 3 and 4: decide the kind, rejecting schemes no source can load.
            val kind = kindOf(rawReference, location)

            // Step 5: percent-decode the fragment before anyone reads it as a JSON Pointer.
            val fragment = rawFragment?.let(::percentDecode)?.ifEmpty { null }

            return ReferenceUri(
                raw = trimmedReference,
                kind = kind,
                location = location,
                fragment = fragment,
            )
        }

        /** [parse] that answers `null` instead of throwing, for callers that only want to probe. */
        fun parseOrNull(rawReference: String): ReferenceUri? =
            runCatching { parse(rawReference) }.getOrNull()

        /**
         * Decides which source will load a reference, from its location alone.
         *
         * @param rawReference only used to build the error message, so that it names what the
         *                     author actually wrote
         * @param location the part of the reference before the `#`, or `null` when there is none
         */
        private fun kindOf(rawReference: String, location: String?): ReferenceKind {
            // No location: the reference never leaves the document it was written in.
            if (location == null) return ReferenceKind.LOCAL

            val scheme = ReferenceSyntax.schemeOf(location)
                // No scheme at all: a filesystem path, absolute, relative or a bare file name.
                ?: return ReferenceKind.FILE

            return when (scheme) {
                HTTP_SCHEME, HTTPS_SCHEME -> ReferenceKind.REMOTE
                FILE_SCHEME -> ReferenceKind.FILE
                // Extension point: a new scheme is added here, next to the source that loads it.
                else -> throw ReferenceUriSyntaxException(
                    rawReference,
                    "'$scheme' references are not supported - use a file path, http or https",
                )
            }
        }

        /**
         * Decodes the percent escapes of a URI fragment.
         *
         * Deliberately hand written instead of using `java.net.URLDecoder`, which implements HTML
         * form decoding rather than URI decoding and would turn a `+` into a space - a real
         * possibility in a message name such as `#/messages/order+created`.
         *
         * Anything that is not a well formed escape is passed through untouched, so a fragment
         * containing a bare `%` still resolves instead of failing the whole reference.
         */
        private fun percentDecode(fragment: String): String {
            if (!fragment.contains('%')) return fragment

            val decoded = StringBuilder(fragment.length)
            // Consecutive escapes are collected before being turned into text, because one
            // character may be spread over several escapes (`%D0%BC` is a single Cyrillic letter).
            val escapedBytes = ByteArrayOutputStream()

            fun flushEscapedBytes() {
                if (escapedBytes.size() == 0) return
                decoded.append(String(escapedBytes.toByteArray(), StandardCharsets.UTF_8))
                escapedBytes.reset()
            }

            var index = 0
            while (index < fragment.length) {
                val character = fragment[index]
                val escapedByte = if (character == '%' && index + 2 < fragment.length) {
                    fragment.substring(index + 1, index + 3).toIntOrNull(radix = 16)
                } else {
                    null
                }

                if (escapedByte == null) {
                    flushEscapedBytes()
                    decoded.append(character)
                    index++
                } else {
                    escapedBytes.write(escapedByte)
                    index += 3
                }
            }
            flushEscapedBytes()

            return decoded.toString()
        }
    }
}

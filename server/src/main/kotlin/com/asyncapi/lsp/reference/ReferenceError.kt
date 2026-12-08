// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference

import com.asyncapi.lsp.reference.format.DocumentFormat
import java.net.URI

/**
 * Everything that can go wrong while resolving a reference, as data rather than as a message.
 *
 * The previous implementation reported failures as free text produced by `require` and `check`,
 * which meant the UI could tell the user *that* something failed but could never tell *what kind*
 * of failure it was - and therefore could never offer the one action that would fix it. Naming
 * every outcome makes the difference between "Reference resolution error: File not found:
 * /opt/x.yaml" and a panel with a *Create file* button.
 *
 * Every error carries the data its remedy needs: the host to allow, the path to create, the
 * status code to explain, the pointer that did not match. [presentableMessage] is what to show
 * when there is no better rendering; [cause] is kept for the log and for a details view, and is
 * never shown as the primary message.
 *
 * ### Adding a failure mode
 *
 * Add a subclass here, carrying the data the UI would need to act on it, and handle it where
 * failures are rendered. Because this is a sealed hierarchy, the compiler will point at every
 * place that has to decide what to do about the new case - which is the reason it is sealed.
 *
 * @property presentableMessage one sentence, addressed to the user, naming what failed and where
 * @property cause the underlying exception when there was one, for logging and details views
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
sealed class ReferenceError(
    val presentableMessage: String,
    val cause: Throwable? = null,
) {

    /**
     * The reference could not be read at all - it is empty, names an unsupported scheme, or its
     * location is not a usable path or URI.
     *
     * This is a problem with the document, not with the environment: retrying, allowing a host or
     * creating a file will not change the outcome. The reference has to be edited.
     */
    class MalformedReference(
        val rawReference: String,
        val reason: String,
        cause: Throwable? = null,
    ) : ReferenceError("Malformed reference '$rawReference': $reason", cause)

    /**
     * The referenced file does not exist.
     *
     * Carries both the path that was looked for and the text the author wrote, because a relative
     * reference is almost never wrong in isolation - it is wrong relative to where it was written,
     * and seeing both halves is what makes the mistake obvious.
     */
    class FileNotFound(
        val path: String,
        val rawReference: String,
    ) : ReferenceError("File not found: $path (referenced as '$rawReference')")

    /** The referenced file exists but cannot be read - permissions, or it is a directory. */
    class FileNotReadable(
        val path: String,
        val reason: String,
        cause: Throwable? = null,
    ) : ReferenceError("File is not readable: $path - $reason", cause)

    /**
     * The reference points at a host that has not been allowed yet, and the user chose to deny it,
     * or a decision was recorded as *denied* earlier.
     *
     * A host with *no* decision yet does not produce an error at all - it produces
     * [ReferenceResolution.AwaitingAccessDecision], because nothing has failed and nothing has
     * been attempted. This error means the answer was no.
     */
    class HostNotAllowed(
        val host: String,
        val url: URI,
    ) : ReferenceError(
        "Access to '$host' is not allowed. Change it with the 'asyncapi.references.remote.allowedHosts' setting.",
    )

    /** The server answered, but with a status that is not a success. */
    class HttpFailure(
        val statusCode: Int,
        val url: URI,
        val reasonPhrase: String? = null,
    ) : ReferenceError(
        "HTTP $statusCode${reasonPhrase?.let { " $it" }.orEmpty()} while fetching $url",
    )

    /** The request never produced an answer - DNS, TLS, connection refused, proxy trouble. */
    class NetworkFailure(
        val url: URI,
        cause: Throwable,
    ) : ReferenceError("Could not reach $url: ${cause.message ?: cause::class.simpleName}", cause)

    /** The request took longer than the configured timeout. */
    class Timeout(
        val url: URI,
        val timeoutMillis: Long,
        cause: Throwable? = null,
    ) : ReferenceError("Timed out after ${timeoutMillis} ms while fetching $url", cause)

    /**
     * The document is larger than the configured limit and was not read to the end.
     *
     * A guard rather than a diagnosis: a reference is expected to name a schema, and a response of
     * unbounded size is far more likely to be a wrong URL than a very large schema.
     */
    class SizeExceeded(
        val url: URI,
        val limitBytes: Long,
    ) : ReferenceError("Document at $url is larger than the ${limitBytes} byte limit")

    /** The document was fetched but could not be parsed as the format it claims to be. */
    class ParseFailure(
        val uri: URI,
        val format: DocumentFormat,
        val detail: String,
        cause: Throwable? = null,
    ) : ReferenceError("Could not parse $uri as $format: $detail", cause)

    /**
     * The reference addresses an element inside a document whose format has no way to address
     * elements - an XML or XSD document, or one whose format could not be determined.
     *
     * The document itself resolved: dropping the fragment would produce a usable result.
     */
    class FragmentNotSupported(
        val uri: URI,
        val format: DocumentFormat,
        val pointer: String,
    ) : ReferenceError(
        "'#$pointer' cannot be addressed inside a $format document ($uri) - " +
            "reference the whole document instead",
    )

    /**
     * The document resolved, but the path the fragment spells out arrives at nothing.
     *
     * An ordinary outcome, not a breakage: a reference is free to name something a document does
     * not contain, and saying so plainly is the whole job here.
     *
     * [resolvedUpTo] is the part of the pointer that did match and [availableKeys] is what was
     * found there, so the UI can say "there is no `myMessage` in `#/components/messages`, but
     * there is `myMessages`" instead of only reporting the whole pointer as missing.
     */
    class FragmentNotFound(
        val uri: URI,
        val pointer: String,
        val resolvedUpTo: String,
        val availableKeys: List<String>,
    ) : ReferenceError(
        buildString {
            append("'#").append(pointer).append("' points to nothing in ").append(uri)
            if (resolvedUpTo.isNotEmpty()) append(" (resolved up to '#").append(resolvedUpTo).append("')")
            if (availableKeys.isNotEmpty()) {
                append(". Available there: ").append(availableKeys.joinToString(", "))
            }
        },
    )

    /**
     * The reference leads back to a document already being resolved on the way here.
     *
     * [chain] is that path, in the order the documents lead into each other, so the message can
     * show the loop rather than only announce it.
     */
    class CircularReference(
        val chain: List<ReferenceIdentity>,
    ) : ReferenceError(
        "Circular reference: ${chain.joinToString(" -> ")}",
    )

    /**
     * References nested deeper than the configured limit.
     *
     * Cycles are caught by [CircularReference]; this guards the other case - a chain that is not a
     * loop but is unreasonably long, usually a generated document.
     */
    class DepthExceeded(
        val maxDepth: Int,
    ) : ReferenceError("Reference chain is deeper than the limit of $maxDepth")

    /**
     * Resolution was stopped before it finished, because the panel was closed, the document was
     * re-read, or the project was closed.
     *
     * Not a failure of the reference. A UI showing this as an error is showing the user a problem
     * they do not have, so it is normally rendered as "not resolved" or not rendered at all.
     */
    class Cancelled(
        val reason: String,
    ) : ReferenceError("Reference resolution was cancelled: $reason")

    /** Full detail for a log or a "show details" action. Never the primary message. */
    fun technicalDetails(): String = cause?.stackTraceToString() ?: presentableMessage

    override fun toString(): String = presentableMessage
}

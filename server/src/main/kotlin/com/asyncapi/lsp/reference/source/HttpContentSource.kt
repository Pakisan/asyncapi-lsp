// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference.source

import com.asyncapi.lsp.reference.ReferenceError
import com.asyncapi.lsp.reference.ReferenceUri
import com.asyncapi.lsp.reference.cache.CachedDocument
import com.asyncapi.lsp.reference.cache.DocumentCache
import com.asyncapi.lsp.reference.cache.NoopDocumentCache
import com.asyncapi.lsp.reference.format.FormatRegistry
import com.asyncapi.lsp.reference.policy.RemoteAccessPolicy
import com.asyncapi.lsp.reference.policy.RemoteHostAccess
import com.asyncapi.lsp.reference.policy.ResolutionLimits
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.nio.charset.UnsupportedCharsetException
import java.time.Duration

/**
 * Fetches documents referenced over `http` and `https`.
 *
 * ### What happens on the way to a response
 *
 * 1. **The host is checked before anything is sent.** A host with no recorded decision produces
 *    [SourceLoadResult.AccessDecisionRequired] and *no request*; a denied host fails immediately.
 *    This is the whole point of [RemoteAccessPolicy]: opening a document must not by itself cause
 *    traffic to whatever the document names.
 * 2. **The cache is consulted.** Today that is [NoopDocumentCache] and always misses; see
 *    [DocumentCache] for what a real implementation adds and why the call sites already exist.
 * 3. **Redirects are followed by hand, one hop at a time.** The client is configured never to
 *    follow them itself, because a redirect is a change of host and therefore a new question for
 *    the access policy. Letting the client follow redirects would let an allowed host hand the
 *    IDE off to one that was never allowed - the allowlist would be checked once, on a URL that is
 *    not the one finally fetched.
 * 4. **The body is read under a size limit.** The stream is read rather than the whole response
 *    materialised, so a response that turns out to be enormous is abandoned instead of loaded.
 * 5. **The result is cached and returned**, together with the media type the server reported,
 *    which is the strongest signal [FormatRegistry] has about how to read the document.
 *
 * ### What this class does not do
 *
 * It does not build its own [HttpClient]. The client carries the user's proxy configuration, which
 * lives in the IDE's settings, and it is expensive enough that one instance should be shared
 * rather than created per request - the previous implementation built one per reference, each with
 * its own selector and executor threads. The client is supplied by the caller for both reasons.
 *
 * @param httpClient the shared client to send with, already carrying proxy and connect timeout
 * @param accessPolicy decides which hosts may be reached
 * @param limits timeouts, size limit
 * @param cache consulted before every request and filled after every response
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
class HttpContentSource(
    private val httpClient: HttpClient,
    private val accessPolicy: RemoteAccessPolicy,
    private val limits: ResolutionLimits = ResolutionLimits(),
    private val cache: DocumentCache = NoopDocumentCache,
) : ContentSource {

    override val name: String = "HTTP"

    override fun supports(documentUri: URI): Boolean =
        documentUri.scheme?.lowercase() in SUPPORTED_SCHEMES

    override suspend fun load(documentUri: URI, reference: ReferenceUri): SourceLoadResult {
        var currentUri = documentUri

        // One iteration per redirect hop. The loop exists so that every hop is checked against the
        // access policy and against the cache, exactly as the first URL was.
        repeat(MAX_REDIRECTS + 1) {
            val gateResult = checkAccess(currentUri, reference)
            if (gateResult != null) return gateResult

            cache.find(currentUri)?.let { return SourceLoadResult.Loaded(it.document) }

            when (val outcome = fetchHop(currentUri, reference)) {
                // A redirect hands back the next URL and the loop starts over, re-asking every
                // question for the new host.
                is HopOutcome.Redirect -> currentUri = outcome.location
                is HopOutcome.Finished -> return outcome.result
            }
        }

        return SourceLoadResult.Failed(
            ReferenceError.NetworkFailure(
                documentUri,
                IOException("More than $MAX_REDIRECTS redirects while fetching $documentUri"),
            ),
        )
    }

    /**
     * Asks the access policy about the host of [uri].
     *
     * @return the result to answer [load] with, or `null` when the host is allowed and the request
     *         may go ahead
     */
    private fun checkAccess(uri: URI, reference: ReferenceUri): SourceLoadResult? {
        val host = uri.host
            ?: return SourceLoadResult.Failed(
                ReferenceError.MalformedReference(reference.raw, "'$uri' has no host"),
            )

        return when (accessPolicy.decisionFor(host.lowercase())) {
            null -> SourceLoadResult.AccessDecisionRequired(host, uri)
            RemoteHostAccess.DENIED -> SourceLoadResult.Failed(ReferenceError.HostNotAllowed(host, uri))
            RemoteHostAccess.ALLOWED -> null
        }
    }

    /** Sends one request and reads its response, translating every failure into an outcome. */
    private suspend fun fetchHop(uri: URI, reference: ReferenceUri): HopOutcome {
        val request = HttpRequest.newBuilder(uri)
            .GET()
            .timeout(Duration.ofMillis(limits.readTimeoutMillis))
            .build()

        val response = try {
            // `runInterruptible` is what makes cancellation work: closing the panel interrupts the
            // blocking send instead of leaving it to finish into a result nobody wants.
            runInterruptible(Dispatchers.IO) {
                httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream())
            }
        } catch (timeout: HttpTimeoutException) {
            return failedHop(ReferenceError.Timeout(uri, limits.readTimeoutMillis, timeout))
        } catch (io: IOException) {
            return failedHop(ReferenceError.NetworkFailure(uri, io))
        }

        return read(uri, response)
    }

    /** Turns one HTTP response into either the next hop or a final result. */
    private fun read(uri: URI, response: HttpResponse<InputStream>): HopOutcome {
        val statusCode = response.statusCode()

        if (statusCode in REDIRECT_STATUS_CODES) {
            val location = response.headers().firstValue(LOCATION_HEADER).orElse(null)
                ?: return failedHop(
                    ReferenceError.HttpFailure(statusCode, uri, "redirect without a Location header"),
                )
            // Resolved against the current URL, because a Location may legitimately be relative.
            return HopOutcome.Redirect(uri.resolve(location).normalize())
        }

        if (statusCode !in SUCCESS_STATUS_CODES) {
            return failedHop(ReferenceError.HttpFailure(statusCode, uri))
        }

        val declaredContentType = response.headers().firstValue(CONTENT_TYPE_HEADER).orElse(null)
        val declaredLength = response.headers().firstValueAsLong(CONTENT_LENGTH_HEADER).orElse(-1)
        if (declaredLength > limits.maxDocumentSizeBytes) {
            return failedHop(ReferenceError.SizeExceeded(uri, limits.maxDocumentSizeBytes))
        }

        val body: ByteArray = try {
            response.body().use { readWithin(it, limits.maxDocumentSizeBytes) }
                ?: return failedHop(ReferenceError.SizeExceeded(uri, limits.maxDocumentSizeBytes))
        } catch (io: IOException) {
            return failedHop(ReferenceError.NetworkFailure(uri, io))
        }

        val document = SourceDocument(
            uri = uri,
            text = String(body, charsetOf(declaredContentType)),
            mediaType = FormatRegistry.normaliseMediaType(declaredContentType),
        )

        cache.store(
            uri,
            CachedDocument(
                document = document,
                entityTag = response.headers().firstValue(ENTITY_TAG_HEADER).orElse(null),
                lastModified = response.headers().firstValue(LAST_MODIFIED_HEADER).orElse(null),
            ),
        )

        return HopOutcome.Finished(SourceLoadResult.Loaded(document))
    }

    /**
     * Reads at most [limitBytes] from [stream], or answers `null` when there is more than that.
     *
     * One byte beyond the limit is enough to know the document is too large, so the rest is never
     * read.
     */
    private fun readWithin(stream: InputStream, limitBytes: Long): ByteArray? {
        val readBytes = stream.readNBytes((limitBytes + 1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        return if (readBytes.size > limitBytes) null else readBytes
    }

    /**
     * The charset the response declared, defaulting to UTF-8.
     *
     * An unusable or unknown charset falls back to UTF-8 rather than failing the reference: text
     * that is slightly wrong is still something the reader can look at, while a failure over a
     * misspelt charset name is not.
     */
    private fun charsetOf(contentType: String?): Charset {
        val declaredCharset = contentType
            ?.split(';')
            ?.map { it.trim() }
            ?.firstOrNull { it.startsWith(CHARSET_PARAMETER, ignoreCase = true) }
            ?.substringAfter('=')
            ?.trim('"', ' ')
            ?: return StandardCharsets.UTF_8

        return try {
            Charset.forName(declaredCharset)
        } catch (_: UnsupportedCharsetException) {
            StandardCharsets.UTF_8
        } catch (_: IllegalArgumentException) {
            StandardCharsets.UTF_8
        }
    }

    private fun failedHop(error: ReferenceError): HopOutcome =
        HopOutcome.Finished(SourceLoadResult.Failed(error))

    /** What one request/response hop produced. */
    private sealed interface HopOutcome {
        data class Redirect(val location: URI) : HopOutcome
        data class Finished(val result: SourceLoadResult) : HopOutcome
    }

    companion object {
        private val SUPPORTED_SCHEMES = setOf("http", "https")
        private val SUCCESS_STATUS_CODES = 200..299
        private val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)

        private const val MAX_REDIRECTS = 5

        private const val LOCATION_HEADER = "Location"
        private const val CONTENT_TYPE_HEADER = "Content-Type"
        private const val CONTENT_LENGTH_HEADER = "Content-Length"
        private const val ENTITY_TAG_HEADER = "ETag"
        private const val LAST_MODIFIED_HEADER = "Last-Modified"
        private const val CHARSET_PARAMETER = "charset="
    }
}

package com.asyncapi.lsp.reference.lsp

import com.asyncapi.lsp.documentpath.DocumentPath
import com.asyncapi.lsp.reference.CoalescingDocumentLoader
import com.asyncapi.lsp.reference.DefaultReferenceResolver
import com.asyncapi.lsp.reference.DocumentLoadOutcome
import com.asyncapi.lsp.reference.ReferenceIdentity
import com.asyncapi.lsp.reference.ReferenceResolution
import com.asyncapi.lsp.reference.ReferenceUri
import com.asyncapi.lsp.reference.ResolutionOrigin
import com.asyncapi.lsp.reference.ResolvedContent
import com.asyncapi.lsp.reference.SourceDocumentLoader
import com.asyncapi.lsp.reference.policy.ResolutionLimits
import com.asyncapi.lsp.reference.source.HttpContentSource
import com.asyncapi.lsp.syntax.SyntaxNode
import com.asyncapi.lsp.workspace.DocumentStore
import com.asyncapi.lsp.workspace.ParsedDocument
import com.asyncapi.lsp.workspace.Settings
import com.asyncapi.lsp.workspace.Uris
import kotlinx.coroutines.CoroutineScope
import java.net.URI
import java.net.http.HttpClient
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/** A place a reference leads to: the document and the node the pointer names. */
data class ReferenceTarget(val document: ParsedDocument, val node: SyntaxNode, val identity: ReferenceIdentity)

/**
 * LSP-facing front of the reference engine copied from the plugin.
 */
class ReferenceService(
    private val store: DocumentStore,
    settings: () -> Settings,
    scope: CoroutineScope,
    private val limits: ResolutionLimits = ResolutionLimits(),
) {
    val policy = SessionRemoteAccessPolicy(settings)
    val cache = MemoryDocumentCache()

    private val http: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(Duration.ofMillis(limits.connectTimeoutMillis))
        .build()

    private val loader = CoalescingDocumentLoader(
        SourceDocumentLoader(
            listOf(
                WorkspaceContentSource(store),
                HttpContentSource(http, policy, limits, cache),
            ),
        ),
        scope,
    )

    val resolver = DefaultReferenceResolver(loader, limits = limits)

    /** Remote documents met while resolving, parsed for navigation (key: the http(s) URI). */
    private val remoteDocuments = ConcurrentHashMap<URI, ParsedDocument>()

    fun origin(document: ParsedDocument): ResolutionOrigin = ResolutionOrigin(
        baseUri = document.javaUri,
        baseDocument = lazy {
            ResolvedContent(document.javaUri, document.format, null, document.text, document.json)
        },
    )

    /** Follows [raw] to the end of its chain. */
    suspend fun resolve(document: ParsedDocument, raw: String): ReferenceResolution {
        val result = resolver.resolve(raw, origin(document))
        if (result is ReferenceResolution.Resolved) remember(result.document)
        return result
    }

    /** Where [raw] itself points, without following references met at the target. */
    suspend fun firstHop(document: ParsedDocument, raw: String): ReferenceTarget? {
        val reference = runCatching { ReferenceUri.parse(raw) }.getOrNull() ?: return null
        val identity = runCatching { ReferenceIdentity.of(document.javaUri, reference) }.getOrNull() ?: return null
        return locate(identity, reference.fragmentPath ?: DocumentPath.ROOT)
    }

    /** The final target of [raw], following every hop. */
    suspend fun finalTarget(document: ParsedDocument, raw: String): ReferenceTarget? {
        val resolved = resolve(document, raw) as? ReferenceResolution.Resolved ?: return null
        val identity = resolved.target ?: return null
        return locate(identity, DocumentPath.ofJsonPointer(identity.pointer))
    }

    suspend fun locate(identity: ReferenceIdentity, path: DocumentPath = DocumentPath.ofJsonPointer(identity.pointer)): ReferenceTarget? {
        val target = documentAt(identity.documentUri) ?: return null
        val root = target.root ?: return null
        val node = root.find(path) ?: return null
        return ReferenceTarget(target, node, identity)
    }

    /** The document at [uri]: open or on disk for files, fetched (subject to the host policy) for http(s). */
    suspend fun documentAt(uri: URI): ParsedDocument? {
        if (!RemoteUris.isRemote(uri)) return store.get(uri.toString())
        remoteDocuments[uri]?.let { return it }
        val outcome = loader.load(uri, ReferenceUri.parse(uri.toString()))
        return (outcome as? DocumentLoadOutcome.Loaded)?.let { remember(it.document) }
    }

    /** Text of an already fetched remote document, for the `asyncapi/remoteContent` request. */
    fun remoteText(virtualOrRemote: String): String? {
        val uri = Uris.toUri(virtualOrRemote)
        return remoteDocuments[uri]?.text ?: cache.find(uri)?.document?.text
    }

    private fun remember(content: ResolvedContent): ParsedDocument? {
        if (!RemoteUris.isRemote(content.uri)) return store.get(content.uri.toString())
        return remoteDocuments.compute(content.uri) { _, existing ->
            if (existing != null && existing.text == content.text) existing
            else ParsedDocument(RemoteUris.toVirtual(content.uri), 0, content.text)
        }
    }

    fun forgetRemote() {
        remoteDocuments.clear()
        cache.clear()
    }
}

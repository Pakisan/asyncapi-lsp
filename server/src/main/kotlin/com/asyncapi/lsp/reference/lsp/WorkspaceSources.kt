package com.asyncapi.lsp.reference.lsp

import com.asyncapi.lsp.reference.ReferenceError
import com.asyncapi.lsp.reference.ReferenceUri
import com.asyncapi.lsp.reference.cache.CachedDocument
import com.asyncapi.lsp.reference.cache.DocumentCache
import com.asyncapi.lsp.reference.policy.RemoteAccessPolicy
import com.asyncapi.lsp.reference.policy.RemoteHostAccess
import com.asyncapi.lsp.reference.source.ContentSource
import com.asyncapi.lsp.reference.source.SourceDocument
import com.asyncapi.lsp.reference.source.SourceLoadResult
import com.asyncapi.lsp.workspace.DocumentStore
import com.asyncapi.lsp.workspace.Settings
import com.asyncapi.lsp.workspace.Uris
import java.net.URI
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap

/**
 * `file:` documents. Replaces the plugin's `VirtualFileContentSource`: unsaved editor text comes
 * from the [DocumentStore], everything else from the filesystem.
 */
class WorkspaceContentSource(private val store: DocumentStore) : ContentSource {
    override val name: String = "File"

    override fun supports(documentUri: URI): Boolean = documentUri.scheme.equals("file", ignoreCase = true)

    override suspend fun load(documentUri: URI, reference: ReferenceUri): SourceLoadResult {
        store.openDocument(documentUri.toString())?.let {
            return SourceLoadResult.Loaded(SourceDocument(documentUri, it.text, null))
        }
        val path = Uris.pathOf(documentUri)
            ?: return SourceLoadResult.Failed(
                ReferenceError.MalformedReference(reference.raw, "'$documentUri' is not a usable file path"),
            )
        if (!Files.exists(path)) {
            return SourceLoadResult.Failed(ReferenceError.FileNotFound(path.toString(), reference.raw))
        }
        if (Files.isDirectory(path)) {
            return SourceLoadResult.Failed(ReferenceError.FileNotReadable(path.toString(), "it is a directory"))
        }
        val document = store.get(documentUri.toString())
            ?: return SourceLoadResult.Failed(ReferenceError.FileNotReadable(path.toString(), "read failed"))
        return SourceLoadResult.Loaded(SourceDocument(documentUri, document.text, null))
    }
}

/**
 * Remote host decisions. Settings (`asyncapi.references.remote.allowedHosts` / `deniedHosts`) are
 * the persistent part; choices made through code actions last for the session, because a language
 * server cannot write the user's settings file.
 */
class SessionRemoteAccessPolicy(private val settings: () -> Settings) : RemoteAccessPolicy {
    private val session = ConcurrentHashMap<String, RemoteHostAccess>()

    override fun decisionFor(host: String): RemoteHostAccess? {
        val key = host.lowercase()
        session[key]?.let { return it }
        val current = settings()
        return when {
            key in current.deniedHosts -> RemoteHostAccess.DENIED
            key in current.allowedHosts || "*" in current.allowedHosts -> RemoteHostAccess.ALLOWED
            else -> null
        }
    }

    override fun allow(host: String) {
        session[host.lowercase()] = RemoteHostAccess.ALLOWED
    }

    override fun deny(host: String) {
        session[host.lowercase()] = RemoteHostAccess.DENIED
    }

    override fun forget(host: String) {
        session.remove(host.lowercase())
    }

    override fun decisions(): Map<String, RemoteHostAccess> {
        val current = settings()
        return buildMap {
            current.allowedHosts.forEach { put(it, RemoteHostAccess.ALLOWED) }
            current.deniedHosts.forEach { put(it, RemoteHostAccess.DENIED) }
            putAll(session)
        }
    }
}

/** In-memory HTTP cache with a time-to-live. */
class MemoryDocumentCache(private val ttlMillis: Long = 10 * 60 * 1000) : DocumentCache {
    private val entries = ConcurrentHashMap<URI, CachedDocument>()

    override fun find(documentUri: URI): CachedDocument? {
        val entry = entries[documentUri] ?: return null
        if (System.currentTimeMillis() - entry.storedAtEpochMillis > ttlMillis) {
            entries.remove(documentUri)
            return null
        }
        return entry
    }

    override fun store(documentUri: URI, entry: CachedDocument) {
        entries[documentUri] = entry
    }

    override fun invalidate(documentUri: URI) {
        entries.remove(documentUri)
    }

    override fun clear() = entries.clear()
}

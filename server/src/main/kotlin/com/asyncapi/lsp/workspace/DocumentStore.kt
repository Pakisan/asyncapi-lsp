package com.asyncapi.lsp.workspace

import org.apache.logging.log4j.LogManager
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.util.concurrent.ConcurrentHashMap

/**
 * Open documents (the client owns their text) plus a cache of closed files read from disk.
 *
 * Snapshots are immutable [ParsedDocument]s, so features can work on one while edits arrive.
 */
class DocumentStore {
    private val log = LogManager.getLogger(DocumentStore::class.java)
    private val open = ConcurrentHashMap<String, ParsedDocument>()
    private val disk = ConcurrentHashMap<String, Pair<FileTime, ParsedDocument>>()

    fun open(uri: String, version: Int, text: String, languageId: String?): ParsedDocument =
        ParsedDocument(uri, version, text, languageId).also { open[it.key] = it }

    fun update(document: ParsedDocument) {
        open[document.key] = document
    }

    fun close(uri: String): ParsedDocument? = open.remove(Uris.key(uri))

    fun openDocument(uri: String): ParsedDocument? = open[Uris.key(uri)]

    fun openDocuments(): Collection<ParsedDocument> = open.values

    fun isOpen(uri: String): Boolean = open.containsKey(Uris.key(uri))

    /** The open document, or the file on disk (cached by modification time), or `null`. */
    fun get(uri: String): ParsedDocument? {
        val key = Uris.key(uri)
        open[key]?.let { return it }
        val path = Uris.pathOf(key) ?: return null
        return try {
            if (!Files.isRegularFile(path)) {
                disk.remove(key)
                return null
            }
            val modified = Files.getLastModifiedTime(path)
            disk[key]?.takeIf { it.first == modified }?.let { return it.second }
            val text = Files.readString(path)
            ParsedDocument(key, -1, text).also { disk[key] = modified to it }
        } catch (e: Exception) {
            log.debug("Cannot read {}: {}", path, e.message)
            null
        }
    }

    fun forgetDisk(uri: String) {
        disk.remove(Uris.key(uri))
    }
}

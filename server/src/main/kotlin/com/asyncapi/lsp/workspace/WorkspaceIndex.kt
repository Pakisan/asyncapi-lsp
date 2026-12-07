package com.asyncapi.lsp.workspace

import com.asyncapi.lsp.ServerContext
import com.asyncapi.lsp.reference.ReferenceIdentity
import com.asyncapi.lsp.semantics.Model
import com.asyncapi.lsp.spec.ObjectKind
import com.asyncapi.lsp.spec.SpecKind
import org.apache.logging.log4j.LogManager
import org.eclipse.lsp4j.Range
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.ConcurrentHashMap

/** A `$ref` somewhere in the workspace, with the place it points at (first hop). */
data class IndexedRef(
    val uri: String,
    val range: Range,
    val raw: String,
    val holderPointer: String,
    val targetKey: String,
)

/** A named AsyncAPI object somewhere in the workspace. */
data class IndexedDefinition(
    val uri: String,
    val name: String,
    val kind: ObjectKind,
    val pointer: String,
    val range: Range,
    val selectionRange: Range,
) {
    val key: String get() = targetKey(uri, pointer)
}

data class IndexedFile(
    val key: String,
    val uri: String,
    val spec: SpecKind,
    val definitions: List<IndexedDefinition>,
    val refs: List<IndexedRef>,
)

fun targetKey(uri: String, pointer: String): String = Uris.key(uri) + "#" + pointer
fun targetKey(identity: ReferenceIdentity): String = Uris.key(identity.documentUri) + "#" + identity.pointer

/**
 * Definitions and `$ref` edges of every AsyncAPI-related file in the workspace: open documents,
 * plus files found by scanning the workspace folders. Feeds references, rename, code lens,
 * implementations, workspace symbols and type hierarchy.
 */
class WorkspaceIndex(private val context: ServerContext) {
    private val log = LogManager.getLogger(WorkspaceIndex::class.java)
    private val files = ConcurrentHashMap<String, IndexedFile>()

    @Volatile
    var roots: List<Path> = emptyList()

    fun scan() {
        if (!context.settings.workspaceScan) return
        var count = 0
        val limit = context.settings.maxIndexedFiles
        for (root in roots) {
            if (!Files.isDirectory(root)) continue
            try {
                Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult =
                        if (dir != root && dir.fileName.toString() in IGNORED_DIRECTORIES) FileVisitResult.SKIP_SUBTREE
                        else FileVisitResult.CONTINUE

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (count >= limit) return FileVisitResult.TERMINATE
                        val name = file.fileName.toString().lowercase()
                        if (EXTENSIONS.none { name.endsWith(it) } || attrs.size() > MAX_FILE_SIZE) return FileVisitResult.CONTINUE
                        val uri = Uris.fromPath(file)
                        if (context.store.isOpen(uri)) return FileVisitResult.CONTINUE
                        val text = runCatching { Files.readString(file) }.getOrNull() ?: return FileVisitResult.CONTINUE
                        if (!text.contains("asyncapi") && !text.contains("\$ref")) return FileVisitResult.CONTINUE
                        context.store.get(uri)?.let { update(it) }
                        count++
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(file: Path, exc: java.io.IOException): FileVisitResult = FileVisitResult.CONTINUE
                })
            } catch (e: Exception) {
                log.warn("Workspace scan of {} failed: {}", root, e.message)
            }
        }
        log.info("Indexed {} files", files.size)
    }

    fun update(document: ParsedDocument) {
        val refs = Model.refSites(document).mapNotNull { site ->
            val identity = site.firstHop(document) ?: return@mapNotNull null
            IndexedRef(document.uri, document.range(site.value), site.raw, site.holderPath.asJsonPointer(), targetKey(identity))
        }
        val definitions = Model.definitions(document).map {
            IndexedDefinition(document.uri, it.name, it.kind, it.pointer, document.range(it.property), document.range(it.property.key))
        }
        if (!document.isSpec && refs.isEmpty()) {
            files.remove(document.key)
            return
        }
        files[document.key] = IndexedFile(document.key, document.uri, document.spec, definitions, refs)
    }

    fun remove(uri: String) {
        files.remove(Uris.key(uri))
    }

    fun file(uri: String): IndexedFile? = files[Uris.key(uri)]

    fun all(): Collection<IndexedFile> = files.values

    /** Every `$ref` whose first hop lands exactly on [key] (`<uri>#<pointer>`). */
    fun referencesTo(key: String): List<IndexedRef> = files.values.flatMap { f -> f.refs.filter { it.targetKey == key } }

    /** Every `$ref` whose first hop lands on [key] or inside it. */
    fun referencesInto(key: String): List<IndexedRef> = files.values.flatMap { f ->
        f.refs.filter { it.targetKey == key || it.targetKey.startsWith("$key/") }
    }

    /** `true` when some indexed AsyncAPI file references the document [uri]. */
    fun isReferenced(uri: String): Boolean {
        val prefix = Uris.key(uri) + "#"
        return files.values.any { f -> f.spec != SpecKind.None && f.refs.any { it.targetKey.startsWith(prefix) } }
    }

    /** Files with a `$ref` into the document [uri] (for re-validation when it changes). */
    fun dependents(uri: String): List<String> {
        val prefix = Uris.key(uri) + "#"
        val self = Uris.key(uri)
        return files.values.filter { f -> f.key != self && f.refs.any { it.targetKey.startsWith(prefix) } }.map { it.uri }
    }

    fun definitions(): Sequence<IndexedDefinition> = files.values.asSequence().flatMap { it.definitions }

    private companion object {
        val EXTENSIONS = listOf(".json", ".yaml", ".yml")
        const val MAX_FILE_SIZE = 8L * 1024 * 1024
        val IGNORED_DIRECTORIES = setOf(
            ".git", ".idea", ".vscode", ".gradle", "node_modules", "build", "target", "dist", "out", ".venv", "venv",
        )
    }
}

package com.asyncapi.lsp.harness

import com.asyncapi.lsp.AsyncAPILanguageServer
import org.eclipse.lsp4j.ClientCapabilities
import org.eclipse.lsp4j.CompletionCapabilities
import org.eclipse.lsp4j.CompletionItemCapabilities
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.HoverCapabilities
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializeResult
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.MarkupKind
import org.eclipse.lsp4j.MessageActionItem
import org.eclipse.lsp4j.MessageParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.ShowMessageRequestParams
import org.eclipse.lsp4j.TextDocumentClientCapabilities
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.WorkspaceFolder
import org.eclipse.lsp4j.launch.LSPLauncher
import org.eclipse.lsp4j.services.LanguageClient
import org.eclipse.lsp4j.services.LanguageServer
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * A real client talking JSON-RPC to an in-process server over piped streams, so every test goes
 * through the same serialization and dispatch an editor would.
 */
class LspHarness(private val workspace: Path) : AutoCloseable {

    private val diagnostics = ConcurrentHashMap<String, CompletableFuture<PublishDiagnosticsParams>>()
    private val executor = Executors.newCachedThreadPool()

    private val client = object : LanguageClient {
        override fun telemetryEvent(`object`: Any?) = Unit
        override fun publishDiagnostics(params: PublishDiagnosticsParams) {
            diagnostics.compute(params.uri) { _, current ->
                if (current == null || current.isDone) CompletableFuture.completedFuture(params) else current.apply { complete(params) }
            }
        }
        override fun showMessage(messageParams: MessageParams) = Unit
        override fun showMessageRequest(requestParams: ShowMessageRequestParams): CompletableFuture<MessageActionItem> =
            CompletableFuture.completedFuture(null)
        override fun logMessage(message: MessageParams) = Unit
    }

    val server: LanguageServer
    private val serverImpl = AsyncAPILanguageServer(exitOnExit = false)

    init {
        val clientToServer = PipedOutputStream()
        val serverIn = PipedInputStream(clientToServer, 1 shl 20)
        val serverToClient = PipedOutputStream()
        val clientIn = PipedInputStream(serverToClient, 1 shl 20)

        val serverLauncher = LSPLauncher.createServerLauncher(serverImpl, serverIn, serverToClient, executor, null)
        serverImpl.connect(serverLauncher.remoteProxy)
        serverLauncher.startListening()

        val clientLauncher = LSPLauncher.createClientLauncher(client, clientIn, clientToServer, executor, null)
        clientLauncher.startListening()
        server = clientLauncher.remoteProxy
    }

    fun initialize(): InitializeResult {
        val params = InitializeParams().apply {
            workspaceFolders = listOf(WorkspaceFolder(workspace.toUri().toString(), "workspace"))
            capabilities = ClientCapabilities().apply {
                textDocument = TextDocumentClientCapabilities().apply {
                    hover = HoverCapabilities(listOf(MarkupKind.MARKDOWN, MarkupKind.PLAINTEXT), false)
                    completion = CompletionCapabilities(CompletionItemCapabilities(true))
                }
            }
        }
        val result = server.initialize(params).get(30, TimeUnit.SECONDS)
        server.initialized(InitializedParams())
        return result
    }

    fun write(relative: String, text: String): String {
        val file = workspace.resolve(relative)
        file.parent.createDirectories()
        file.writeText(text)
        return file.toUri().toString()
    }

    /** Writes [text] to disk and opens it; returns the URI. */
    fun open(relative: String, text: String): String {
        val uri = write(relative, text)
        val languageId = if (relative.endsWith(".json")) "json" else "yaml"
        diagnostics.remove(uri)
        server.textDocumentService.didOpen(DidOpenTextDocumentParams(TextDocumentItem(uri, languageId, 1, text)))
        return uri
    }

    fun diagnostics(uri: String): PublishDiagnosticsParams =
        diagnostics.computeIfAbsent(uri) { CompletableFuture() }.get(30, TimeUnit.SECONDS)

    fun id(uri: String) = TextDocumentIdentifier(uri)

    override fun close() {
        runCatching { server.shutdown().get(5, TimeUnit.SECONDS) }
        server.exit()
        executor.shutdownNow()
    }

    companion object {
        /** Position of the first occurrence of [marker] in [text], offset by [shift] characters. */
        fun position(text: String, marker: String, shift: Int = 0): Position {
            val offset = text.indexOf(marker).also { require(it >= 0) { "'$marker' not found" } } + shift
            val line = text.substring(0, offset).count { it == '\n' }
            val column = offset - (text.lastIndexOf('\n', offset - 1) + 1)
            return Position(line, column)
        }
    }
}

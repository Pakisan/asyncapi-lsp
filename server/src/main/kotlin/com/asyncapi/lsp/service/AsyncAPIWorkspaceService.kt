package com.asyncapi.lsp.service

import com.asyncapi.lsp.ServerContext
import com.asyncapi.lsp.features.CodeActions
import com.asyncapi.lsp.features.SchemaDocuments
import com.asyncapi.lsp.reference.lsp.RemoteUris
import com.asyncapi.lsp.workspace.Settings
import com.asyncapi.lsp.workspace.Uris
import com.google.gson.JsonElement
import com.google.gson.JsonPrimitive
import kotlinx.coroutines.future.future
import kotlinx.coroutines.launch
import org.eclipse.lsp4j.DidChangeConfigurationParams
import org.eclipse.lsp4j.DidChangeWatchedFilesParams
import org.eclipse.lsp4j.DidChangeWorkspaceFoldersParams
import org.eclipse.lsp4j.ExecuteCommandParams
import org.eclipse.lsp4j.FileChangeType
import org.eclipse.lsp4j.RenameFilesParams
import org.eclipse.lsp4j.SymbolInformation
import org.eclipse.lsp4j.TextDocumentContentParams
import org.eclipse.lsp4j.TextDocumentContentResult
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.WorkspaceSymbol
import org.eclipse.lsp4j.WorkspaceSymbolParams
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import org.eclipse.lsp4j.jsonrpc.services.JsonRequest
import org.eclipse.lsp4j.services.WorkspaceService
import java.util.concurrent.CompletableFuture

class AsyncAPIWorkspaceService(
    private val context: ServerContext,
    private val documents: AsyncAPITextDocumentService,
) : WorkspaceService {

    override fun didChangeConfiguration(params: DidChangeConfigurationParams) {
        val pushed = params.settings as? JsonElement
        if (pushed != null && pushed.isJsonObject && pushed.asJsonObject.size() > 0) {
            context.settings = Settings.from(pushed, context.settings)
            documents.revalidateOpenDocuments()
            return
        }
        // Pull model: the notification only says "something changed".
        val client = context.client ?: return
        client.configuration(org.eclipse.lsp4j.ConfigurationParams(listOf(org.eclipse.lsp4j.ConfigurationItem().apply { section = "asyncapi" })))
            .thenAccept { values ->
                (values?.firstOrNull() as? JsonElement)?.let { context.settings = Settings.from(it, context.settings) }
                documents.revalidateOpenDocuments()
            }
    }

    override fun didChangeWatchedFiles(params: DidChangeWatchedFilesParams) {
        context.scope.launch {
            for (change in params.changes) {
                context.store.forgetDisk(change.uri)
                if (context.store.isOpen(change.uri)) continue
                when (change.type) {
                    FileChangeType.Deleted -> context.index.remove(change.uri)
                    else -> context.document(change.uri)?.let { context.index.update(it) }
                }
            }
            documents.revalidateOpenDocuments()
        }
    }

    override fun didChangeWorkspaceFolders(params: DidChangeWorkspaceFoldersParams) {
        val added = params.event.added.mapNotNull { Uris.pathOf(it.uri) }
        val removed = params.event.removed.mapNotNull { Uris.pathOf(it.uri) }
        context.index.roots = context.index.roots.filter { it !in removed } + added
        context.scope.launch { context.index.scan() }
    }

    override fun symbol(params: WorkspaceSymbolParams): CompletableFuture<Either<List<SymbolInformation>, List<WorkspaceSymbol>>> =
        context.scope.future { Either.forRight(documents.workspaceSymbols(params.query.orEmpty())) }

    override fun resolveWorkspaceSymbol(workspaceSymbol: WorkspaceSymbol): CompletableFuture<WorkspaceSymbol> =
        CompletableFuture.completedFuture(workspaceSymbol)

    override fun willRenameFiles(params: RenameFilesParams): CompletableFuture<WorkspaceEdit?> =
        context.scope.future { documents.rename.willRenameFiles(params.files) }

    override fun didRenameFiles(params: RenameFilesParams) {
        params.files.forEach {
            context.index.remove(it.oldUri)
            context.store.forgetDisk(it.oldUri)
            context.document(it.newUri)?.let { document -> context.index.update(document) }
        }
    }

    override fun executeCommand(params: ExecuteCommandParams): CompletableFuture<Any?> {
        val argument = params.arguments?.firstOrNull()?.let { if (it is JsonPrimitive) it.asString else it.toString().trim('"') }
        when (params.command) {
            CodeActions.COMMAND_ALLOW_HOST -> argument?.let { context.references.policy.allow(it) }
            CodeActions.COMMAND_DENY_HOST -> argument?.let { context.references.policy.deny(it) }
            CodeActions.COMMAND_REVALIDATE -> context.references.forgetRemote()
            else -> return CompletableFuture.failedFuture(
                ResponseErrorException(ResponseError(ResponseErrorCode.InvalidParams, "Unknown command ${params.command}", null)),
            )
        }
        documents.revalidateOpenDocuments()
        return CompletableFuture.completedFuture(null)
    }

    /** LSP 3.18 `workspace/textDocumentContent`: remote documents and bundled JSON Schemas. */
    override fun textDocumentContent(params: TextDocumentContentParams): CompletableFuture<TextDocumentContentResult> =
        context.scope.future {
            val uri = params.uri
            val text = when {
                RemoteUris.isVirtual(uri) -> context.references.remoteText(uri)
                    ?: context.references.documentAt(Uris.toUri(uri))?.text
                else -> SchemaDocuments.text(uri)
            } ?: throw ResponseErrorException(ResponseError(ResponseErrorCode.InvalidParams, "No content for $uri", null))
            TextDocumentContentResult(text)
        }

    /** Same as `workspace/textDocumentContent`, for clients older than LSP 3.18. */
    @JsonRequest(value = "asyncapi/remoteContent", useSegment = false)
    fun remoteContent(params: TextDocumentContentParams): CompletableFuture<TextDocumentContentResult> = textDocumentContent(params)
}

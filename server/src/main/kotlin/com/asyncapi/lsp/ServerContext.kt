package com.asyncapi.lsp

import com.asyncapi.lsp.reference.lsp.ReferenceService
import com.asyncapi.lsp.workspace.DocumentStore
import com.asyncapi.lsp.workspace.ParsedDocument
import com.asyncapi.lsp.workspace.Settings
import com.asyncapi.lsp.workspace.WorkspaceIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.eclipse.lsp4j.ClientCapabilities
import org.eclipse.lsp4j.services.LanguageClient

/** Everything features share. One per server instance. */
class ServerContext {
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val store = DocumentStore()

    @Volatile
    var settings: Settings = Settings()

    @Volatile
    var client: LanguageClient? = null

    @Volatile
    var clientCapabilities: ClientCapabilities = ClientCapabilities()

    val references = ReferenceService(store, { settings }, scope)
    val index = WorkspaceIndex(this)

    fun document(uri: String): ParsedDocument? = store.get(uri)

    val supportsMarkdown: Boolean
        get() = clientCapabilities.textDocument?.hover?.contentFormat?.contains("markdown") != false

    val supportsSnippets: Boolean
        get() = clientCapabilities.textDocument?.completion?.completionItem?.snippetSupport == true
}

package com.asyncapi.lsp

import com.asyncapi.lsp.features.CodeActions
import com.asyncapi.lsp.features.SemanticTokensFeature
import com.asyncapi.lsp.reference.lsp.RemoteUris
import com.asyncapi.lsp.features.SchemaDocuments
import com.asyncapi.lsp.service.AsyncAPITextDocumentService
import com.asyncapi.lsp.service.AsyncAPIWorkspaceService
import com.asyncapi.lsp.workspace.Settings
import com.asyncapi.lsp.workspace.Uris
import com.google.gson.JsonElement
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.apache.logging.log4j.LogManager
import org.eclipse.lsp4j.CodeActionKind
import org.eclipse.lsp4j.CodeActionOptions
import org.eclipse.lsp4j.CodeLensOptions
import org.eclipse.lsp4j.CompletionOptions
import org.eclipse.lsp4j.ConfigurationItem
import org.eclipse.lsp4j.ConfigurationParams
import org.eclipse.lsp4j.DiagnosticRegistrationOptions
import org.eclipse.lsp4j.DidChangeWatchedFilesRegistrationOptions
import org.eclipse.lsp4j.DocumentLinkOptions
import org.eclipse.lsp4j.DocumentOnTypeFormattingOptions
import org.eclipse.lsp4j.ExecuteCommandOptions
import org.eclipse.lsp4j.FileOperationFilter
import org.eclipse.lsp4j.FileOperationOptions
import org.eclipse.lsp4j.FileOperationPattern
import org.eclipse.lsp4j.FileOperationsServerCapabilities
import org.eclipse.lsp4j.FileSystemWatcher
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializeResult
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.Registration
import org.eclipse.lsp4j.RegistrationParams
import org.eclipse.lsp4j.RenameOptions
import org.eclipse.lsp4j.SaveOptions
import org.eclipse.lsp4j.SemanticTokensServerFull
import org.eclipse.lsp4j.SemanticTokensWithRegistrationOptions
import org.eclipse.lsp4j.ServerCapabilities
import org.eclipse.lsp4j.ServerInfo
import org.eclipse.lsp4j.SetTraceParams
import org.eclipse.lsp4j.SignatureHelpOptions
import org.eclipse.lsp4j.TextDocumentContentRegistrationOptions
import org.eclipse.lsp4j.TextDocumentSyncKind
import org.eclipse.lsp4j.TextDocumentSyncOptions
import org.eclipse.lsp4j.WorkspaceFoldersOptions
import org.eclipse.lsp4j.WorkspaceServerCapabilities
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.eclipse.lsp4j.services.LanguageClient
import org.eclipse.lsp4j.services.LanguageClientAware
import org.eclipse.lsp4j.services.LanguageServer
import org.eclipse.lsp4j.services.TextDocumentService
import org.eclipse.lsp4j.services.WorkspaceService
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import kotlin.system.exitProcess

class AsyncAPILanguageServer(
    /** Tests run several servers in one JVM: they must not exit it. */
    private val exitOnExit: Boolean = true,
) : LanguageServer, LanguageClientAware {

    private val log = LogManager.getLogger(AsyncAPILanguageServer::class.java)
    val context = ServerContext()
    private val textDocumentService = AsyncAPITextDocumentService(context)
    private val workspaceService = AsyncAPIWorkspaceService(context, textDocumentService)

    @Volatile
    private var shutdownRequested = false

    override fun connect(client: LanguageClient) {
        context.client = client
    }

    override fun initialize(params: InitializeParams): CompletableFuture<InitializeResult> {
        context.clientCapabilities = params.capabilities ?: context.clientCapabilities
        context.settings = Settings.from(params.initializationOptions as? JsonElement)
        context.index.roots = buildList {
            params.workspaceFolders?.forEach { folder -> Uris.pathOf(folder.uri)?.let { add(it) } }
            if (isEmpty()) {
                @Suppress("DEPRECATION")
                params.rootUri?.let { Uris.pathOf(it)?.let(::add) }
            }
        }
        textDocumentService.pullDiagnostics = params.capabilities?.textDocument?.diagnostic != null

        val capabilities = ServerCapabilities().apply {
            setTextDocumentSync(TextDocumentSyncOptions().apply {
                openClose = true
                change = TextDocumentSyncKind.Incremental
                setSave(SaveOptions(false))
            })
            completionProvider = CompletionOptions(false, listOf("\"", ":", "/", "#", "{", "'"))
            setHoverProvider(true)
            signatureHelpProvider = SignatureHelpOptions(listOf("{"), listOf(","))
            setDefinitionProvider(true)
            setDeclarationProvider(true)
            setTypeDefinitionProvider(true)
            setImplementationProvider(true)
            setReferencesProvider(true)
            setDocumentHighlightProvider(true)
            setDocumentSymbolProvider(true)
            setWorkspaceSymbolProvider(true)
            setCodeActionProvider(CodeActionOptions(listOf(
                CodeActionKind.QuickFix, CodeActionKind.RefactorExtract, CodeActionKind.RefactorInline,
                "${CodeActionKind.Source}.convert", "${CodeActionKind.Source}.sortKeys",
            )))
            codeLensProvider = CodeLensOptions(false)
            setDocumentFormattingProvider(true)
            setDocumentRangeFormattingProvider(true)
            documentOnTypeFormattingProvider = DocumentOnTypeFormattingOptions("}", listOf("]"))
            setRenameProvider(RenameOptions(true))
            setFoldingRangeProvider(true)
            setSelectionRangeProvider(true)
            semanticTokensProvider = SemanticTokensWithRegistrationOptions(SemanticTokensFeature.LEGEND, SemanticTokensServerFull(true), true)
            setInlayHintProvider(true)
            documentLinkProvider = DocumentLinkOptions(false)
            setTypeHierarchyProvider(true)
            executeCommandProvider = ExecuteCommandOptions(listOf(
                CodeActions.COMMAND_ALLOW_HOST, CodeActions.COMMAND_DENY_HOST, CodeActions.COMMAND_REVALIDATE,
            ))
            if (textDocumentService.pullDiagnostics) {
                diagnosticProvider = DiagnosticRegistrationOptions(true, false).apply { identifier = "asyncapi" }
            }
            workspace = WorkspaceServerCapabilities().apply {
                workspaceFolders = WorkspaceFoldersOptions().apply {
                    supported = true
                    setChangeNotifications(true)
                }
                fileOperations = FileOperationsServerCapabilities().apply {
                    val filters = listOf(
                        FileOperationFilter(FileOperationPattern("**/*.{json,yaml,yml,avsc}"), "file"),
                        FileOperationFilter(FileOperationPattern("**/"), "file"),
                    )
                    willRename = FileOperationOptions(filters)
                }
                textDocumentContent = TextDocumentContentRegistrationOptions(listOf(RemoteUris.SCHEME, SchemaDocuments.SCHEME))
            }
        }
        val info = ServerInfo("AsyncAPI Language Server", javaClass.`package`?.implementationVersion ?: "1.0.0-SNAPSHOT")
        return CompletableFuture.completedFuture(InitializeResult(capabilities, info))
    }

    override fun initialized(params: InitializedParams) {
        val client = context.client ?: return
        // Pick up the `asyncapi` settings section, then watch files and index the workspace.
        if (context.clientCapabilities.workspace?.configuration == true) {
            client.configuration(ConfigurationParams(listOf(ConfigurationItem().apply { section = "asyncapi" })))
                .thenAccept { values ->
                    (values?.firstOrNull() as? JsonElement)?.let { context.settings = Settings.from(it, context.settings) }
                }
        }
        if (context.clientCapabilities.workspace?.didChangeWatchedFiles?.dynamicRegistration == true) {
            val watchers = listOf("**/*.json", "**/*.yaml", "**/*.yml", "**/*.avsc").map { FileSystemWatcher(Either.forLeft(it)) }
            client.registerCapability(RegistrationParams(listOf(
                Registration("asyncapi-watch", "workspace/didChangeWatchedFiles", DidChangeWatchedFilesRegistrationOptions(watchers)),
            )))
        }
        context.scope.launch {
            context.index.scan()
            textDocumentService.revalidateOpenDocuments()
        }
    }

    fun addRoots(added: List<Path>, removed: List<Path>) {
        context.index.roots = context.index.roots.filter { it !in removed } + added
        context.scope.launch { context.index.scan() }
    }

    override fun shutdown(): CompletableFuture<Any> {
        shutdownRequested = true
        context.scope.cancel()
        return CompletableFuture.completedFuture(null)
    }

    override fun exit() {
        log.info("Exit requested (shutdown received: {})", shutdownRequested)
        if (exitOnExit) exitProcess(if (shutdownRequested) 0 else 1)
    }

    override fun setTrace(params: SetTraceParams) = Unit

    override fun getTextDocumentService(): TextDocumentService = textDocumentService

    override fun getWorkspaceService(): WorkspaceService = workspaceService
}

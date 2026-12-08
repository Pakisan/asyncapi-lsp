package com.asyncapi.lsp.service

import com.asyncapi.lsp.ServerContext
import com.asyncapi.lsp.features.CodeActions
import com.asyncapi.lsp.features.Completion
import com.asyncapi.lsp.features.Decorations
import com.asyncapi.lsp.features.Diagnostics
import com.asyncapi.lsp.features.Formatting
import com.asyncapi.lsp.features.HoverFeature
import com.asyncapi.lsp.features.Navigation
import com.asyncapi.lsp.features.Rename
import com.asyncapi.lsp.features.SemanticTokensFeature
import com.asyncapi.lsp.features.Signature
import com.asyncapi.lsp.features.Structure
import com.asyncapi.lsp.syntax.LineIndex
import com.asyncapi.lsp.workspace.ParsedDocument
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.future
import kotlinx.coroutines.launch
import org.apache.logging.log4j.LogManager
import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.CodeActionParams
import org.eclipse.lsp4j.CodeLens
import org.eclipse.lsp4j.CodeLensParams
import org.eclipse.lsp4j.Command
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionList
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.DeclarationParams
import org.eclipse.lsp4j.DefinitionParams
import org.eclipse.lsp4j.DidChangeTextDocumentParams
import org.eclipse.lsp4j.DidCloseTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.DidSaveTextDocumentParams
import org.eclipse.lsp4j.DocumentDiagnosticParams
import org.eclipse.lsp4j.DocumentDiagnosticReport
import org.eclipse.lsp4j.DocumentFormattingParams
import org.eclipse.lsp4j.DocumentHighlight
import org.eclipse.lsp4j.DocumentHighlightParams
import org.eclipse.lsp4j.DocumentLink
import org.eclipse.lsp4j.DocumentLinkParams
import org.eclipse.lsp4j.DocumentOnTypeFormattingParams
import org.eclipse.lsp4j.DocumentRangeFormattingParams
import org.eclipse.lsp4j.DocumentSymbol
import org.eclipse.lsp4j.DocumentSymbolParams
import org.eclipse.lsp4j.FoldingRange
import org.eclipse.lsp4j.FoldingRangeRequestParams
import org.eclipse.lsp4j.Hover
import org.eclipse.lsp4j.HoverParams
import org.eclipse.lsp4j.ImplementationParams
import org.eclipse.lsp4j.InlayHint
import org.eclipse.lsp4j.InlayHintParams
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.LocationLink
import org.eclipse.lsp4j.PrepareRenameDefaultBehavior
import org.eclipse.lsp4j.PrepareRenameParams
import org.eclipse.lsp4j.PrepareRenameResult
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ReferenceParams
import org.eclipse.lsp4j.RelatedFullDocumentDiagnosticReport
import org.eclipse.lsp4j.RelatedUnchangedDocumentDiagnosticReport
import org.eclipse.lsp4j.RenameParams
import org.eclipse.lsp4j.SelectionRange
import org.eclipse.lsp4j.SelectionRangeParams
import org.eclipse.lsp4j.SemanticTokens
import org.eclipse.lsp4j.SemanticTokensDelta
import org.eclipse.lsp4j.SemanticTokensDeltaParams
import org.eclipse.lsp4j.SemanticTokensParams
import org.eclipse.lsp4j.SemanticTokensRangeParams
import org.eclipse.lsp4j.SignatureHelp
import org.eclipse.lsp4j.SignatureHelpParams
import org.eclipse.lsp4j.SymbolInformation
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.TypeDefinitionParams
import org.eclipse.lsp4j.TypeHierarchyItem
import org.eclipse.lsp4j.TypeHierarchyPrepareParams
import org.eclipse.lsp4j.TypeHierarchySubtypesParams
import org.eclipse.lsp4j.TypeHierarchySupertypesParams
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.eclipse.lsp4j.jsonrpc.messages.Either3
import org.eclipse.lsp4j.services.TextDocumentService
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

class AsyncAPITextDocumentService(private val context: ServerContext) : TextDocumentService {
    private val log = LogManager.getLogger(AsyncAPITextDocumentService::class.java)

    val diagnostics = Diagnostics(context)
    val navigation = Navigation(context)
    private val completion = Completion(context)
    private val hover = HoverFeature(context)
    private val structure = Structure(context)
    private val semanticTokens = SemanticTokensFeature()
    private val decorations = Decorations(context, navigation)
    val formatting = Formatting(context)
    val rename = Rename(context)
    private val codeActions = CodeActions(context, formatting)

    /** `true` when the client pulls diagnostics (`textDocument/diagnostic`); otherwise they are pushed. */
    @Volatile
    var pullDiagnostics: Boolean = false

    private val pending = ConcurrentHashMap<String, Job>()
    private val lastReports = ConcurrentHashMap<String, Pair<String, List<org.eclipse.lsp4j.Diagnostic>>>()

    private val scope: CoroutineScope get() = context.scope

    /** Runs a request on the server's coroutine scope; cancelling the future cancels the work. */
    private fun <T> request(uri: String, default: T, block: suspend (ParsedDocument) -> T): CompletableFuture<T> = scope.future {
        val document = context.document(uri) ?: return@future default
        try {
            block(document)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: org.eclipse.lsp4j.jsonrpc.ResponseErrorException) {
            throw e
        } catch (e: Exception) {
            log.warn("Request on {} failed", uri, e)
            default
        }
    }

    // ---- synchronisation -----------------------------------------------------------------------

    override fun didOpen(params: DidOpenTextDocumentParams) {
        val item = params.textDocument
        val document = context.store.open(item.uri, item.version, item.text, item.languageId)
        context.index.update(document)
        schedule(document.uri, immediate = true)
    }

    override fun didChange(params: DidChangeTextDocumentParams) {
        val uri = params.textDocument.uri
        val current = context.store.openDocument(uri) ?: return
        var text = current.text
        params.contentChanges.forEach { text = LineIndex.apply(text, it) }
        val document = ParsedDocument(current.uri, params.textDocument.version, text, null)
        context.store.update(document)
        schedule(uri)
    }

    override fun didClose(params: DidCloseTextDocumentParams) {
        val uri = params.textDocument.uri
        context.store.close(uri)
        pending.remove(com.asyncapi.lsp.workspace.Uris.key(uri))?.cancel()
        semanticTokens.forget(com.asyncapi.lsp.workspace.Uris.key(uri))
        // Closed files stay indexed from disk (or drop out if they are not AsyncAPI).
        context.document(uri)?.let { context.index.update(it) } ?: context.index.remove(uri)
        if (!pullDiagnostics) context.client?.publishDiagnostics(PublishDiagnosticsParams(uri, emptyList()))
    }

    override fun didSave(params: DidSaveTextDocumentParams) {
        context.store.forgetDisk(params.textDocument.uri)
    }

    /** Re-validates [uri] after a short pause, then the documents that reference it. */
    fun schedule(uri: String, immediate: Boolean = false) {
        val key = com.asyncapi.lsp.workspace.Uris.key(uri)
        pending.remove(key)?.cancel()
        pending[key] = scope.launch {
            if (!immediate) delay(context.settings.diagnosticsDelayMillis)
            val document = context.store.openDocument(uri) ?: return@launch
            context.index.update(document)
            if (pullDiagnostics) {
                context.client?.refreshDiagnostics()
            } else {
                publish(document)
                context.index.dependents(uri).filter { context.store.isOpen(it) }.forEach { dependent ->
                    context.store.openDocument(dependent)?.let { publish(it) }
                }
            }
        }
    }

    private suspend fun publish(document: ParsedDocument) {
        val result = diagnostics.compute(document)
        context.client?.publishDiagnostics(PublishDiagnosticsParams(document.uri, result, document.version.takeIf { it >= 0 }))
    }

    fun revalidateOpenDocuments() {
        if (pullDiagnostics) {
            context.client?.refreshDiagnostics()
        } else {
            context.store.openDocuments().forEach { schedule(it.uri, immediate = true) }
        }
    }

    // ---- diagnostics (pull) --------------------------------------------------------------------

    override fun diagnostic(params: DocumentDiagnosticParams): CompletableFuture<DocumentDiagnosticReport> =
        request(params.textDocument.uri, DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(emptyList()))) { document ->
            val result = diagnostics.compute(document)
            val resultId = Integer.toHexString((document.version.toString() + result.hashCode()).hashCode())
            val previous = lastReports.put(document.key, resultId to result)
            if (params.previousResultId != null && previous?.first == params.previousResultId && previous.second == result) {
                lastReports[document.key] = previous
                DocumentDiagnosticReport(RelatedUnchangedDocumentDiagnosticReport(previous.first))
            } else {
                DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(result).apply { this.resultId = resultId })
            }
        }

    // ---- language features ---------------------------------------------------------------------

    override fun completion(params: CompletionParams): CompletableFuture<Either<List<CompletionItem>, CompletionList>> =
        request(params.textDocument.uri, Either.forRight(CompletionList(emptyList()))) { document ->
            Either.forRight(completion.complete(document, document.offset(params.position)))
        }

    override fun resolveCompletionItem(unresolved: CompletionItem): CompletableFuture<CompletionItem> =
        CompletableFuture.completedFuture(unresolved)

    override fun hover(params: HoverParams): CompletableFuture<Hover?> =
        request(params.textDocument.uri, null) { hover.hover(it, it.offset(params.position)) }

    override fun signatureHelp(params: SignatureHelpParams): CompletableFuture<SignatureHelp?> =
        request(params.textDocument.uri, null) { Signature.help(it, it.offset(params.position)) }

    override fun definition(params: DefinitionParams): CompletableFuture<Either<List<Location>, List<LocationLink>>> =
        request(params.textDocument.uri, Either.forRight(emptyList())) {
            Either.forRight(navigation.definition(it, it.offset(params.position)))
        }

    override fun declaration(params: DeclarationParams): CompletableFuture<Either<List<Location>, List<LocationLink>>> =
        request(params.textDocument.uri, Either.forRight(emptyList())) {
            Either.forRight(navigation.declaration(it, it.offset(params.position)))
        }

    override fun typeDefinition(params: TypeDefinitionParams): CompletableFuture<Either<List<Location>, List<LocationLink>>> =
        request(params.textDocument.uri, Either.forRight(emptyList())) {
            Either.forRight(navigation.typeDefinition(it, it.offset(params.position)))
        }

    override fun implementation(params: ImplementationParams): CompletableFuture<Either<List<Location>, List<LocationLink>>> =
        request(params.textDocument.uri, Either.forLeft(emptyList())) {
            Either.forLeft(navigation.implementations(it, it.offset(params.position)))
        }

    override fun references(params: ReferenceParams): CompletableFuture<List<Location>> =
        request(params.textDocument.uri, emptyList()) {
            navigation.references(it, it.offset(params.position), params.context?.isIncludeDeclaration ?: true)
        }

    override fun documentHighlight(params: DocumentHighlightParams): CompletableFuture<List<DocumentHighlight>> =
        request(params.textDocument.uri, emptyList()) { navigation.highlights(it, it.offset(params.position)) }

    override fun documentSymbol(params: DocumentSymbolParams): CompletableFuture<List<Either<SymbolInformation, DocumentSymbol>>> =
        request(params.textDocument.uri, emptyList()) { document ->
            structure.documentSymbols(document).map { Either.forRight<SymbolInformation, DocumentSymbol>(it) }
        }

    fun workspaceSymbols(query: String) = structure.workspaceSymbols(query)

    override fun foldingRange(params: FoldingRangeRequestParams): CompletableFuture<List<FoldingRange>> =
        request(params.textDocument.uri, emptyList()) { structure.foldingRanges(it) }

    override fun selectionRange(params: SelectionRangeParams): CompletableFuture<List<SelectionRange>> =
        request(params.textDocument.uri, emptyList()) { document ->
            structure.selectionRanges(document, params.positions.map { document.offset(it) })
        }

    override fun semanticTokensFull(params: SemanticTokensParams): CompletableFuture<SemanticTokens> =
        request(params.textDocument.uri, SemanticTokens(emptyList())) { semanticTokens.full(it) }

    override fun semanticTokensFullDelta(params: SemanticTokensDeltaParams): CompletableFuture<Either<SemanticTokens, SemanticTokensDelta>> =
        request(params.textDocument.uri, Either.forLeft(SemanticTokens(emptyList()))) {
            semanticTokens.delta(it, params.previousResultId)
        }

    override fun semanticTokensRange(params: SemanticTokensRangeParams): CompletableFuture<SemanticTokens> =
        request(params.textDocument.uri, SemanticTokens(emptyList())) { semanticTokens.range(it, params.range) }

    override fun documentLink(params: DocumentLinkParams): CompletableFuture<List<DocumentLink>> =
        request(params.textDocument.uri, emptyList()) { decorations.documentLinks(it) }

    override fun inlayHint(params: InlayHintParams): CompletableFuture<List<InlayHint>> =
        request(params.textDocument.uri, emptyList()) { decorations.inlayHints(it, params.range) }

    override fun codeLens(params: CodeLensParams): CompletableFuture<List<CodeLens>> =
        request(params.textDocument.uri, emptyList()) { decorations.codeLenses(it) }

    override fun resolveCodeLens(unresolved: CodeLens): CompletableFuture<CodeLens> = CompletableFuture.completedFuture(unresolved)

    override fun codeAction(params: CodeActionParams): CompletableFuture<List<Either<Command, CodeAction>>> =
        request(params.textDocument.uri, emptyList()) { document ->
            codeActions.actions(document, params.range, params.context?.diagnostics.orEmpty(), params.context?.only)
                .map { Either.forRight<Command, CodeAction>(it) }
        }

    override fun formatting(params: DocumentFormattingParams): CompletableFuture<List<TextEdit>> =
        request(params.textDocument.uri, emptyList()) { formatting.format(it, params.options) }

    override fun rangeFormatting(params: DocumentRangeFormattingParams): CompletableFuture<List<TextEdit>> =
        request(params.textDocument.uri, emptyList()) { formatting.formatRange(it, params.range, params.options) }

    override fun onTypeFormatting(params: DocumentOnTypeFormattingParams): CompletableFuture<List<TextEdit>> =
        request(params.textDocument.uri, emptyList()) { formatting.onType(it, it.offset(params.position), params.ch, params.options) }

    override fun prepareRename(params: PrepareRenameParams): CompletableFuture<Either3<Range, PrepareRenameResult, PrepareRenameDefaultBehavior>?> =
        request(params.textDocument.uri, null) { document ->
            rename.prepare(document, document.offset(params.position))?.let { Either3.forSecond(it) }
        }

    override fun rename(params: RenameParams): CompletableFuture<WorkspaceEdit?> =
        request(params.textDocument.uri, null) { rename.rename(it, it.offset(params.position), params.newName) }

    override fun prepareTypeHierarchy(params: TypeHierarchyPrepareParams): CompletableFuture<List<TypeHierarchyItem>> =
        request(params.textDocument.uri, emptyList()) { decorations.prepareTypeHierarchy(it, it.offset(params.position)) }

    override fun typeHierarchySupertypes(params: TypeHierarchySupertypesParams): CompletableFuture<List<TypeHierarchyItem>> =
        request(params.item.uri, emptyList()) { decorations.supertypes(params.item) }

    override fun typeHierarchySubtypes(params: TypeHierarchySubtypesParams): CompletableFuture<List<TypeHierarchyItem>> =
        request(params.item.uri, emptyList()) { decorations.subtypes(params.item) }
}

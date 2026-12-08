package com.asyncapi.lsp.harness

import com.asyncapi.lsp.harness.LspHarness.Companion.position
import org.assertj.core.api.Assertions.assertThat
import org.eclipse.lsp4j.CodeActionContext
import org.eclipse.lsp4j.CodeActionParams
import org.eclipse.lsp4j.CodeLensParams
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.DefinitionParams
import org.eclipse.lsp4j.DeclarationParams
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.DocumentFormattingParams
import org.eclipse.lsp4j.DocumentHighlightParams
import org.eclipse.lsp4j.DocumentLinkParams
import org.eclipse.lsp4j.DocumentSymbolParams
import org.eclipse.lsp4j.FoldingRangeRequestParams
import org.eclipse.lsp4j.FormattingOptions
import org.eclipse.lsp4j.HoverParams
import org.eclipse.lsp4j.InlayHintParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.PrepareRenameParams
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ReferenceContext
import org.eclipse.lsp4j.ReferenceParams
import org.eclipse.lsp4j.RenameParams
import org.eclipse.lsp4j.SelectionRangeParams
import org.eclipse.lsp4j.SemanticTokensParams
import org.eclipse.lsp4j.SignatureHelpParams
import org.eclipse.lsp4j.TextDocumentContentParams
import org.eclipse.lsp4j.TypeDefinitionParams
import org.eclipse.lsp4j.TypeHierarchyPrepareParams
import org.eclipse.lsp4j.TypeHierarchySupertypesParams
import org.eclipse.lsp4j.WorkspaceSymbolParams
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.TimeUnit

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FeaturesTest {

    private lateinit var lsp: LspHarness

    private val api = """
        asyncapi: 3.0.0
        info:
          title: Users
          version: 1.0.0
        servers:
          production:
            ${'$'}ref: './servers/production.yaml'
        channels:
          users:
            address: users.{userId}
            parameters:
              userId:
                description: Id of the user
            messages:
              userCreated:
                ${'$'}ref: '#/components/messages/UserCreated'
        operations:
          onUserCreated:
            action: receive
            channel:
              ${'$'}ref: '#/channels/users'
            messages:
              - ${'$'}ref: '#/channels/users/messages/userCreated'
            traits:
              - ${'$'}ref: '#/components/operationTraits/kafka'
          wrongKind:
            action: send
            channel:
              ${'$'}ref: '#/servers/production'
        components:
          operationTraits:
            kafka:
              description: Kafka operation
          messages:
            UserCreated:
              payload:
                type: object
                properties:
                  id:
                    type: string
    """.trimIndent() + "\n"

    private val server = """
        x-asyncapi-server: 3.0.0
        host: kafka.example.com
        protocol: kafka
    """.trimIndent() + "\n"

    private val jsonApi = """
        {
          "asyncapi": "3.0.0",
          "info": { "title": "Json", "version": "1.0.0" },
          "servers": {
            "production": { "${'$'}ref": "./servers/production.yaml" }
          }
        }
    """.trimIndent() + "\n"

    private lateinit var apiUri: String
    private lateinit var serverUri: String
    private lateinit var jsonUri: String

    @BeforeAll
    fun start(@TempDir workspace: Path) {
        lsp = LspHarness(workspace)
        lsp.write("servers/production.yaml", server)
        lsp.initialize()
        apiUri = lsp.open("api.yaml", api)
        serverUri = lsp.open("servers/production.yaml", server)
        jsonUri = lsp.open("api.json", jsonApi)
    }

    @AfterAll
    fun stop() = lsp.close()

    private fun <T> get(future: java.util.concurrent.CompletableFuture<T>): T = future.get(30, TimeUnit.SECONDS)
    private fun at(marker: String, shift: Int = 0, text: String = api) = position(text, marker, shift)

    // ---- diagnostics ----------------------------------------------------------------------------

    @Test
    fun `reports a reference to the wrong kind of object`() {
        val diagnostics = lsp.diagnostics(apiUri).diagnostics
        val kind = diagnostics.filter { it.code?.left == "ref-kind" }
        assertThat(kind).hasSize(1)
        assertThat(kind.single().message.left).isEqualTo("Expected Channel Object, but reference points to Server Object")
        assertThat(kind.single().range.start.line).isEqualTo(at("'#/servers/production'").line)
        assertThat(diagnostics.filter { it.severity == DiagnosticSeverity.Error && it.code?.left != "ref-kind" && it.code?.left != "operation-channel-location" })
            .describedAs("only the wrong-kind reference is an error").isEmpty()
    }

    @Test
    fun `a component file validates against its object schema`() {
        assertThat(lsp.diagnostics(serverUri).diagnostics.filter { it.severity == DiagnosticSeverity.Error }).isEmpty()
    }

    @Test
    fun `a JSON document cannot reference YAML content`() {
        val format = lsp.diagnostics(jsonUri).diagnostics.filter { it.code?.left == "ref-format" }
        assertThat(format).hasSize(1)
        assertThat(format.single().severity).isEqualTo(DiagnosticSeverity.Warning)
    }

    // ---- hover, completion, signature help -------------------------------------------------------

    @Test
    fun `hover documents a key from the spec schema`() {
        val hover = get(lsp.server.textDocumentService.hover(HoverParams(lsp.id(apiUri), at("action: receive", 1))))
        assertThat(hover.contents.right.value).contains("**action**").contains("send").contains("receive")
    }

    @Test
    fun `hover on a reference previews its target`() {
        val hover = get(lsp.server.textDocumentService.hover(HoverParams(lsp.id(apiUri), at("'./servers/production.yaml'", 5))))
        assertThat(hover.contents.right.value).contains("Server").contains("kafka.example.com")
    }

    @Test
    fun `completes keys of the object under the caret`() {
        val text = api.replace("  title: Users\n", "  title: Users\n  \n")
        val uri = lsp.open("keys.yaml", text)
        val list = get(lsp.server.textDocumentService.completion(CompletionParams(lsp.id(uri), position(text, "Users\n  \n", 8)))).right
        assertThat(list.items.map { it.label }).contains("description", "contact", "license")
        assertThat(list.items.map { it.label }).doesNotContain("title", "version")
    }

    @Test
    fun `completes reference values with components of the expected kind`() {
        val text = api.replace("'#/components/operationTraits/kafka'", "'#/'")
        val uri = lsp.open("completion.yaml", text)
        val list = get(lsp.server.textDocumentService.completion(CompletionParams(lsp.id(uri), position(text, "'#/'", 3)))).right
        assertThat(list.items.map { it.label }).contains("#/components/operationTraits/kafka")
    }

    @Test
    fun `signature help lists channel parameters inside an address`() {
        val help = get(lsp.server.textDocumentService.signatureHelp(SignatureHelpParams(lsp.id(apiUri), at("{userId}", 2))))
        assertThat(help.signatures.flatMap { it.parameters.map { p -> p.label.left } }).contains("{userId}")
    }

    // ---- navigation ------------------------------------------------------------------------------

    @Test
    fun `go to definition follows a file reference`() {
        val links = get(lsp.server.textDocumentService.definition(DefinitionParams(lsp.id(apiUri), at("'./servers/production.yaml'", 5)))).right
        assertThat(links.single().targetUri).isEqualTo(serverUri)
    }

    @Test
    fun `go to declaration stops at the first hop of a chain`() {
        val links = get(lsp.server.textDocumentService.declaration(DeclarationParams(lsp.id(apiUri), at("'#/channels/users/messages/userCreated'", 5)))).right
        val target = links.single()
        assertThat(target.targetUri).isEqualTo(apiUri)
        assertThat(target.targetSelectionRange.start.line).isEqualTo(at("      userCreated:").line)
        val definition = get(lsp.server.textDocumentService.definition(DefinitionParams(lsp.id(apiUri), at("'#/channels/users/messages/userCreated'", 5)))).right
        assertThat(definition.single().targetSelectionRange.start.line).isEqualTo(at("    UserCreated:").line)
    }

    @Test
    fun `go to definition of a template parameter`() {
        val links = get(lsp.server.textDocumentService.definition(DefinitionParams(lsp.id(apiUri), at("{userId}", 2)))).right
        assertThat(links.single().targetSelectionRange.start.line).isEqualTo(at("      userId:").line)
    }

    @Test
    fun `finds references to a component`() {
        val references = get(lsp.server.textDocumentService.references(ReferenceParams(lsp.id(apiUri), at("    UserCreated:", 5), ReferenceContext(false))))
        assertThat(references.map { it.range.start.line }).contains(at("'#/components/messages/UserCreated'").line)
    }

    @Test
    fun `highlights all references to the same target`() {
        val highlights = get(lsp.server.textDocumentService.documentHighlight(DocumentHighlightParams(lsp.id(apiUri), at("'#/channels/users'", 3))))
        assertThat(highlights).isNotEmpty
    }

    @Test
    fun `type definition jumps from an operation to its channel`() {
        val links = get(lsp.server.textDocumentService.typeDefinition(TypeDefinitionParams(lsp.id(apiUri), at("  onUserCreated:", 3)))).right
        assertThat(links.map { it.targetSelectionRange.start.line }).contains(at("  users:").line)
    }

    @Test
    fun `type hierarchy lists the traits an operation applies`() {
        val items = get(lsp.server.textDocumentService.prepareTypeHierarchy(TypeHierarchyPrepareParams(lsp.id(apiUri), at("  onUserCreated:", 3))))
        assertThat(items).isNotEmpty
        val supertypes = get(lsp.server.textDocumentService.typeHierarchySupertypes(TypeHierarchySupertypesParams(items.first())))
        assertThat(supertypes.map { it.name }).contains("kafka")
    }

    @Test
    fun `workspace symbols find channels and operations`() {
        val symbols = get(lsp.server.workspaceService.symbol(WorkspaceSymbolParams("onUser"))).right
        assertThat(symbols.map { it.name }).contains("onUserCreated")
    }

    // ---- structure -------------------------------------------------------------------------------

    @Test
    fun `document symbols, folding and selection ranges come from the tree`() {
        val symbols = get(lsp.server.textDocumentService.documentSymbol(DocumentSymbolParams(lsp.id(apiUri))))
        assertThat(symbols.map { it.right.name }).contains("info", "servers", "channels", "operations", "components")
        val folding = get(lsp.server.textDocumentService.foldingRange(FoldingRangeRequestParams(lsp.id(apiUri))))
        assertThat(folding.map { it.startLine }).contains(at("channels:").line)
        val selection = get(lsp.server.textDocumentService.selectionRange(SelectionRangeParams(lsp.id(apiUri), listOf(at("kafka.example", 0, server)))))
        assertThat(selection).hasSize(1)
    }

    @Test
    fun `semantic tokens cover the document`() {
        val tokens = get(lsp.server.textDocumentService.semanticTokensFull(SemanticTokensParams(lsp.id(apiUri))))
        assertThat(tokens.data).isNotEmpty
        assertThat(tokens.data.size % 5).isZero()
    }

    @Test
    fun `inlay hints, document links and code lenses`() {
        val whole = Range(Position(0, 0), Position(api.lines().size, 0))
        val hints = get(lsp.server.textDocumentService.inlayHint(InlayHintParams(lsp.id(apiUri), whole)))
        assertThat(hints.map { it.label.left }).anyMatch { it.contains("Server") }
        val links = get(lsp.server.textDocumentService.documentLink(DocumentLinkParams(lsp.id(apiUri))))
        assertThat(links.map { it.target }).anyMatch { it.startsWith(serverUri) }
        val lenses = get(lsp.server.textDocumentService.codeLens(CodeLensParams(lsp.id(apiUri))))
        assertThat(lenses.map { it.command.title }).anyMatch { it.contains("reference") }
    }

    // ---- editing ---------------------------------------------------------------------------------

    @Test
    fun `rename a component rewrites every reference`() {
        val position = at("    UserCreated:", 5)
        assertThat(get(lsp.server.textDocumentService.prepareRename(PrepareRenameParams(lsp.id(apiUri), position)))).isNotNull
        val edit = get(lsp.server.textDocumentService.rename(RenameParams(lsp.id(apiUri), position, "AccountCreated")))
        val texts: List<String> = edit.changes?.values?.flatten().orEmpty().map { it.newText } +
            edit.documentChanges.orEmpty().flatMap { change -> change.left?.edits.orEmpty().map { e -> e.left?.newText ?: e.right.snippet.value } }
        assertThat(texts).contains("AccountCreated")
        assertThat(texts).anyMatch { it.contains("#/components/messages/AccountCreated") || it == "AccountCreated" }
    }

    @Test
    fun `formats JSON with the requested indentation`() {
        val text = """{"asyncapi":"3.0.0","info":{"title":"T","version":"1"}}"""
        val uri = lsp.open("format.json", text)
        val edits = get(lsp.server.textDocumentService.formatting(DocumentFormattingParams(lsp.id(uri), FormattingOptions(4, true))))
        val formatted = edits.single().newText
        assertThat(formatted).contains("\n    \"info\": {\n        \"title\": \"T\"")
    }

    @Test
    fun `quick fix adds a missing required property`() {
        val text = "asyncapi: 3.0.0\ninfo:\n  title: Missing version\n"
        val uri = lsp.open("missing.yaml", text)
        val missing = lsp.diagnostics(uri).diagnostics.filter { it.code?.left == "schema-required" }
        assertThat(missing.map { it.message.left }).contains("Missing required property 'version'")
        val actions = get(lsp.server.textDocumentService.codeAction(CodeActionParams(lsp.id(uri), missing.first().range, CodeActionContext(missing))))
        assertThat(actions.map { it.right.title }).anyMatch { title -> title.contains("version") }
    }

    @Test
    fun `serves bundled schemas as virtual documents`() {
        val links = get(lsp.server.textDocumentService.typeDefinition(TypeDefinitionParams(lsp.id(apiUri), at("  title: Users", 3)))).right
        val schemaUri = links.first().targetUri
        assertThat(schemaUri).startsWith("asyncapi-schema:")
        val content = get(lsp.server.workspaceService.textDocumentContent(TextDocumentContentParams(schemaUri)))
        assertThat(content.text).contains("\"title\"")
    }
}

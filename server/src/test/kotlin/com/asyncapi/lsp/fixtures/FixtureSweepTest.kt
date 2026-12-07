package com.asyncapi.lsp.fixtures

import com.asyncapi.lsp.ServerContext
import com.asyncapi.lsp.features.Diagnostics
import com.asyncapi.lsp.workspace.ParsedDocument
import kotlinx.coroutines.runBlocking
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readText

/**
 * Runs the diagnostics over the AsyncAPI TCK (`-Dasyncapi.tck=<path>`, default `../../tck`):
 * every `valid*` file must be free of errors and every `invalid*` file must report at least one.
 * Skipped when the TCK checkout is absent.
 */
class FixtureSweepTest {

    private val tck: Path = Path.of(System.getProperty("asyncapi.tck") ?: "../../tck").toAbsolutePath().normalize()

    /**
     * TCK cases the server knowingly disagrees with. Each entry says why; remove it once fixed.
     */
    private val knownGaps: Map<String, String> = buildMap {
        // spec-json-schemas@feat/632: v2.0.0-rc2..v2.6.0 `servers/server.json` points `security.items`
        // at v2/security/securitySchema.json instead of v2/securityRequirements.json.
        val securityBug = "schema bug: server.security items reference Security Scheme instead of Security Requirement"
        listOf(
            "asyncapi-2.0/Security Requirement Object/valid-oauth2-without-scopes.yaml",
            "asyncapi-2.0/Security Requirement Object/valid-openIdConnect-without-scopes.yaml",
            "asyncapi-2.0/Server Object/valid-security.yaml",
        ).forEach { put(it, securityBug) }
        listOf("X509", "apiKey", "asymmetricEncryption", "http", "httpApiKey", "oauth2", "openIdConnect", "symmetricEncryption", "userPassword")
            .forEach { put("asyncapi-2.0/Security Scheme Object/$it/valid.yaml", securityBug) }
        put("asyncapi-2.0/Security Scheme Object/oauth2/valid-empty-flows.yaml", securityBug)
        listOf("gssapi", "plain", "scramSha256", "scramSha512").forEach { put("asyncapi-2.1/Security Scheme Object/$it/valid.yaml", securityBug) }

        put("asyncapi-2.0/Components Object/valid-complete.yaml", "amqp binding schema rejects is=routingKey together with queue")
        put("asyncapi-2.0/AsyncAPI Object/invalid-missing-asyncapi.yaml", "without `asyncapi` the file is not recognised as AsyncAPI")
        put("asyncapi-2.0/Format/invalid-syntax.yaml", "a bare scalar is not recognised as AsyncAPI")
        put("asyncapi-2.0/Format/invalid-json-schema-tag.yaml", "YAML tags are not checked")
        put("asyncapi-2.0/Message Trait Object/invalid-examples-item.yaml", "examples are not validated against the payload schema")
        put("asyncapi-2.0/Server Variable Object/invalid-examples-item.yaml", "server variable examples are not checked against enum")
        put("asyncapi-2.0/Operation Trait Object/invalid-duplicate-operationId.yaml", "operationId uniqueness ignores traits")
        put("asyncapi-2.0/Schema Object/invalid-polymorphism-discriminated-field-not-required.yaml", "discriminator is not checked")
    }

    @TestFactory
    fun tck(): List<DynamicTest> {
        assumeTrue(tck.resolve("tests").exists(), "TCK checkout not found at $tck")
        val files = Files.walk(tck.resolve("tests")).use { stream ->
            stream.filter { it.isRegularFile() && it.name.endsWith(".yaml") }.sorted().toList()
        }
        return files.map { file ->
            val name = tck.relativize(file).toString()
            DynamicTest.dynamicTest(name) {
                val gap = knownGaps[tck.resolve("tests").relativize(file).toString()]
                assumeTrue(gap == null, "Known gap: $gap")
                val errors = errorsIn(file)
                when {
                    file.name.startsWith("valid") -> check(errors.isEmpty()) {
                        "$name: expected no errors, got\n" + errors.joinToString("\n") { "  ${it.range.start.line + 1}: [${code(it)}] ${it.message.left}" }
                    }
                    file.name.startsWith("invalid") -> check(errors.isNotEmpty()) { "$name: expected errors, got none" }
                }
            }
        }
    }

    private val spec: Path = Path.of(System.getProperty("asyncapi.spec") ?: "../../asyncapi/spec").toAbsolutePath().normalize()

    /** The AsyncAPI specification's own v3 examples (`-Dasyncapi.spec=<path>`), including multi-file ones. */
    @TestFactory
    fun specExamples(): List<DynamicTest> {
        assumeTrue(spec.resolve("examples").exists(), "AsyncAPI spec checkout not found at $spec")
        val files = Files.walk(spec.resolve("examples")).use { stream ->
            stream.filter { it.isRegularFile() && (it.name.endsWith(".yml") || it.name.endsWith(".yaml") || it.name.endsWith(".json")) }
                .filter { !it.name.startsWith("not-") }
                .sorted().toList()
        }
        return files.map { file ->
            DynamicTest.dynamicTest(spec.relativize(file).toString()) {
                val errors = errorsIn(file)
                check(errors.isEmpty()) {
                    "${spec.relativize(file)}: expected no errors, got\n" + errors.joinToString("\n") { "  ${it.range.start.line + 1}: [${code(it)}] ${it.message.left}" }
                }
            }
        }
    }

    private fun code(diagnostic: Diagnostic): String = diagnostic.code?.get()?.toString() ?: ""

    private fun errorsIn(file: Path): List<Diagnostic> = runBlocking {
        val document = ParsedDocument(file.toUri().toString(), 1, file.readText())
        Diagnostics(ServerContext()).compute(document).filter { it.severity == DiagnosticSeverity.Error }
    }
}

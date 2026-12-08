package com.asyncapi.lsp.debug

import com.asyncapi.lsp.spec.SchemaStore
import com.asyncapi.lsp.workspace.ParsedDocument
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.readText

class RawValidationDebug {
    @Test
    fun dump() {
        val file = System.getProperty("debug.file") ?: return assumeTrue(false)
        val doc = ParsedDocument(Path.of(file).toUri().toString(), 1, Path.of(file).readText())
        val uri = doc.spec.schemaUriOrNull ?: error("no schema")
        SchemaStore.validator(uri).validate(doc.json).sortedBy { it.evaluationPath.toString() }.forEach {
            println("RAW ${it.type} @${it.instanceLocation} eval=${it.evaluationPath} :: ${it.message}")
        }
    }
}

class DiagnosticsDebug {
    @Test
    fun dump() {
        val file = System.getProperty("debug.file") ?: return assumeTrue(false)
        val doc = ParsedDocument(Path.of(file).toUri().toString(), 1, Path.of(file).readText())
        kotlinx.coroutines.runBlocking { com.asyncapi.lsp.features.Diagnostics(com.asyncapi.lsp.ServerContext()).compute(doc) }.forEach {
            println("DIAG ${it.severity} ${it.range.start.line + 1}:${it.range.start.character} [${it.code?.left}] ${it.message.left}")
        }
    }
}

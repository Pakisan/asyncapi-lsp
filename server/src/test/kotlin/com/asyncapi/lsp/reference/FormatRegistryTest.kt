package com.asyncapi.lsp.reference

import com.asyncapi.lsp.reference.format.DocumentFormat
import com.asyncapi.lsp.reference.format.FormatRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.URI

/**
 * Deciding what a referenced document is written in. Pure unit tests - no IDE fixture involved.
 *
 * @author Pavel Bodiachevskii
 */
class FormatRegistryTest {

    private val registry = FormatRegistry.DEFAULT
    private val remoteUri = URI.create("https://mycatalog.lo/thing")
    private val unnamedFile = URI.create("file:///opt/schemas/noextension")

    // ── the media type the source reported ──────────────────────────────────

    @Test
    fun `reads a media type carrying parameters`() {
        assertEquals(
            DocumentFormat.AVRO_SCHEMA,
            registry.detect(remoteUri, "application/vnd.apache.avro+json;version=1.9.0", "{}"),
        )
        assertEquals(DocumentFormat.JSON, registry.detect(remoteUri, "application/json; charset=utf-8", "{}"))
    }

    @Test
    fun `reads a media type regardless of case`() {
        assertEquals(DocumentFormat.YAML, registry.detect(remoteUri, "Application/YAML", "a: b"))
    }

    @Test
    fun `the media type wins over the extension`() {
        assertEquals(
            DocumentFormat.JSON,
            registry.detect(URI.create("file:///opt/schemas/m.yaml"), "application/json", "{}"),
        )
    }

    // ── the file extension ──────────────────────────────────────────────────

    @Test
    fun `reads the extension when there is no media type`() {
        mapOf(
            "m.json" to DocumentFormat.JSON,
            "m.yaml" to DocumentFormat.YAML,
            "m.yml" to DocumentFormat.YAML,
            "m.avsc" to DocumentFormat.AVRO_SCHEMA,
            "m.xml" to DocumentFormat.XML,
            "m.xsd" to DocumentFormat.XSD,
        ).forEach { (fileName, expectedFormat) ->
            assertEquals(fileName, expectedFormat, registry.detect(URI.create("file:///opt/$fileName"), null, ""))
        }
    }

    // ── the content itself ──────────────────────────────────────────────────

    @Test
    fun `sniffs json, including an array and a byte order mark`() {
        assertEquals(DocumentFormat.JSON, registry.detect(unnamedFile, null, "  [1, 2]"))
        assertEquals(DocumentFormat.JSON, registry.detect(unnamedFile, null, "﻿{}"))
    }

    @Test
    fun `falls back to yaml for anything else that is not blank`() {
        assertEquals(DocumentFormat.YAML, registry.detect(unnamedFile, null, "asyncapi: 3.0.0"))
    }

    @Test
    fun `tells an xml schema from any other xml document`() {
        assertEquals(
            DocumentFormat.XSD,
            registry.detect(unnamedFile, null, """<xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema"></xs:schema>"""),
        )
        assertEquals(DocumentFormat.XML, registry.detect(unnamedFile, null, "<note><to>you</to></note>"))
    }

    @Test
    fun `a blank document is not identified`() {
        assertEquals(DocumentFormat.UNKNOWN, registry.detect(unnamedFile, null, "   "))
    }

    // ── media type normalisation ────────────────────────────────────────────

    @Test
    fun `normalises a media type`() {
        assertEquals(
            "application/vnd.apache.avro+json",
            FormatRegistry.normaliseMediaType(" Application/vnd.apache.avro+JSON;version=1.9.0 "),
        )
    }
}

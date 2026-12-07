package com.asyncapi.lsp.features

import com.asyncapi.lsp.ServerContext
import com.asyncapi.lsp.documentpath.DocumentPath
import com.asyncapi.lsp.reference.ReferenceError
import com.asyncapi.lsp.reference.ReferenceKind
import com.asyncapi.lsp.reference.ReferenceResolution
import com.asyncapi.lsp.reference.ReferenceUri
import com.asyncapi.lsp.reference.lsp.RemoteUris
import com.asyncapi.lsp.semantics.Model
import com.asyncapi.lsp.semantics.RefKinds
import com.asyncapi.lsp.semantics.RefSite
import com.asyncapi.lsp.semantics.SpecRules
import com.asyncapi.lsp.spec.ComponentType
import com.asyncapi.lsp.spec.ObjectKind
import com.asyncapi.lsp.spec.SchemaStore
import com.asyncapi.lsp.spec.SpecKind
import com.asyncapi.lsp.spec.SpecRecognizer
import com.asyncapi.lsp.spec.traverseWithSchemas
import com.asyncapi.lsp.syntax.ObjectNode
import com.asyncapi.lsp.syntax.PropertyNode
import com.asyncapi.lsp.syntax.ScalarNode
import com.asyncapi.lsp.syntax.SyntaxNode
import com.asyncapi.lsp.workspace.ParsedDocument
import com.google.gson.JsonObject
import com.fasterxml.jackson.databind.JsonNode
import com.networknt.schema.ValidationMessage
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import org.apache.logging.log4j.LogManager
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticRelatedInformation
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.DiagnosticTag
import org.eclipse.lsp4j.Location

/** Diagnostic codes that code actions react to. */
object Codes {
    const val SYNTAX = "syntax"
    const val UNSUPPORTED_VERSION = "unsupported-version"
    const val REF_SYNTAX = "ref-syntax"
    const val SCHEMA_REQUIRED = "schema-required"
    const val SCHEMA_ADDITIONAL = "schema-additional-property"
    const val SCHEMA = "schema"
    const val REF_UNRESOLVED = "ref-unresolved"
    const val REF_LOCAL_MISSING = "ref-local-missing"
    const val REF_HOST_UNDECIDED = "ref-host-undecided"
    const val REF_HOST_DENIED = "ref-host-denied"
    const val REF_CYCLE = "ref-cycle"
    const val REF_FORMAT = "ref-format"
    const val REF_KIND = "ref-kind"
    const val DEPRECATED = "deprecated"
}

class Diagnostics(private val context: ServerContext) {
    private val log = LogManager.getLogger(Diagnostics::class.java)

    suspend fun compute(document: ParsedDocument): List<Diagnostic> {
        val result = mutableListOf<Diagnostic>()
        document.syntaxProblems.forEach {
            result += diagnostic(document, it.start, it.end, it.message, DiagnosticSeverity.Error, Codes.SYNTAX)
        }
        if (!context.settings.validate) return result
        val spec = document.spec
        val root = document.root

        when (spec) {
            is SpecKind.Document -> if (!spec.supported) {
                val value = (root as? ObjectNode)?.property("asyncapi")?.value ?: root
                if (value != null) {
                    result += diagnostic(
                        document, value.start, value.end,
                        "Unsupported AsyncAPI version '${spec.version}'. Supported: ${SpecRecognizer.SUPPORTED_VERSIONS.joinToString()}",
                        DiagnosticSeverity.Error, Codes.UNSUPPORTED_VERSION,
                    )
                }
            }
            is SpecKind.Component -> if (!spec.supported) {
                val value = (root as? ObjectNode)?.property(spec.type.marker)?.value ?: root
                if (value != null) {
                    result += diagnostic(
                        document, value.start, value.end,
                        "Unsupported component version '${spec.version}'. Supported: ${ComponentType.SUPPORTED_VERSIONS.joinToString()}",
                        DiagnosticSeverity.Error, Codes.UNSUPPORTED_VERSION,
                    )
                }
            }
            SpecKind.None -> Unit
        }

        // Schema validation needs a tree; when the text does not parse at all there is nothing to check.
        val schemaUri = spec.schemaUriOrNull
        if (schemaUri != null && root != null && document.syntaxProblems.isEmpty()) {
            result += schemaDiagnostics(document, schemaUri)
        }
        if (spec != SpecKind.None) {
            result += deprecations(document)
        }
        SpecRules.check(document).forEach {
            result += diagnostic(
                document, it.start, it.end, it.message,
                if (it.warning) DiagnosticSeverity.Warning else DiagnosticSeverity.Error, it.code,
            )
        }
        if (spec != SpecKind.None || context.index.isReferenced(document.uri)) {
            result += referenceDiagnostics(document)
        }
        return result.distinctBy { Triple(it.range, it.message, it.code?.left) }
    }

    // ---- schema --------------------------------------------------------------------------------

    private fun schemaDiagnostics(document: ParsedDocument, schemaUri: String): List<Diagnostic> {
        val json = document.json ?: return emptyList()
        val messages = try {
            SchemaStore.validator(schemaUri).validate(json)
        } catch (e: Exception) {
            log.warn("Validation against {} failed: {}", schemaUri, e.message)
            return emptyList()
        }
        return condense(document, messages).mapNotNull { toDiagnostic(document, it) }
    }

    /**
     * networknt reports the umbrella failure of every `oneOf`/`anyOf` plus the failures of every
     * branch. Users want the problems of the branch they meant, so:
     *
     * 1. failures on (or under) a `{"$ref": …}` object are dropped: the schema cannot know what the
     *    reference stands for, and the reference diagnostics check the target's kind instead;
     * 2. umbrellas are settled innermost first. A branch left without failures means the umbrella
     *    actually holds, so it and all its branches go; otherwise only the best branch is kept
     *    (fewest failures at the umbrella's own location, then the deepest, then the fewest).
     */
    internal fun condense(document: ParsedDocument?, messages: Collection<ValidationMessage>): List<ValidationMessage> =
        condense(messages) { pointer -> document != null && underReference(document, pointer) }

    internal fun condense(tree: JsonNode, messages: Collection<ValidationMessage>): List<ValidationMessage> =
        condense(messages) { pointer -> underReference(tree, pointer) }

    private fun condense(messages: Collection<ValidationMessage>, masked: (String) -> Boolean): List<ValidationMessage> {
        fun location(message: ValidationMessage) = message.instanceLocation.toString().let { if (it == "$") "" else it }
        fun eval(message: ValidationMessage) = message.evaluationPath.toString()

        val live = messages.filterTo(mutableListOf()) { message -> !masked(location(message)) }
        val branching = setOf("oneOf", "anyOf")
        val umbrellas = live.filter { it.type in branching && !severalValid(it) }.sortedByDescending { eval(it).length }
        for (umbrella in umbrellas) {
            if (umbrella !in live) continue
            val prefix = eval(umbrella) + "/"
            val branches = live.filter { it !== umbrella && eval(it).startsWith(prefix) }
                .groupBy { eval(it).removePrefix(prefix).substringBefore('/') }
            val own = location(umbrella)
            val best = branches.entries.minWithOrNull(
                compareBy<Map.Entry<String, List<ValidationMessage>>> { entry -> entry.value.count { it.type !in branching && location(it) == own } }
                    .thenByDescending { entry -> entry.value.maxOf { location(it).count { c -> c == '/' } } }
                    .thenBy { it.value.size },
            )
            val declared = umbrella.schemaNode?.size() ?: 0
            if (branches.size < declared || best == null) {
                // Some branch produced no failure at all: the umbrella holds.
                live.remove(umbrella)
                branches.values.forEach { live.removeAll(it.toSet()) }
                continue
            }
            branches.filterKeys { it != best.key }.values.forEach { live.removeAll(it.toSet()) }
            live.remove(umbrella)
        }
        return live.sortedBy { location(it) }
    }

    private fun severalValid(message: ValidationMessage): Boolean =
        Regex("""but (\d+) are valid""").find(message.message)?.groupValues?.get(1)?.toIntOrNull()?.let { it > 1 } == true

    private fun underReference(tree: JsonNode, pointer: String): Boolean {
        var path = pointer
        while (true) {
            val node = runCatching { tree.at(path) }.getOrNull()
            if (node != null && node.isObject && node.has("\$ref")) return true
            if (path.isEmpty()) return false
            path = path.substringBeforeLast('/')
        }
    }

    private fun underReference(document: ParsedDocument, pointer: String): Boolean {
        var node: SyntaxNode? = document.nodeAtPointer(pointer) ?: return false
        while (node != null) {
            if ((node as? ObjectNode)?.property("\$ref") != null) return true
            node = node.parent
        }
        return false
    }

    private fun toDiagnostic(document: ParsedDocument, message: ValidationMessage): Diagnostic? {
        val pointer = message.instanceLocation.toString().let { if (it == "$") "" else it }
        val node = document.nodeAtPointer(pointer) ?: document.root ?: return null
        val text = message.message.substringAfter(": ", message.message)
        return when (message.type) {
            "required" -> {
                val missing = message.property ?: message.arguments?.firstOrNull()?.toString().orEmpty()
                val anchor = keyOf(node) ?: node
                diagnostic(
                    document, anchor.start, anchorEnd(anchor), "Missing required property '$missing'",
                    DiagnosticSeverity.Error, Codes.SCHEMA_REQUIRED, data = JsonObject().apply { addProperty("property", missing); addProperty("pointer", pointer) },
                )
            }
            "additionalProperties" -> {
                val name = message.property ?: message.arguments?.firstOrNull()?.toString().orEmpty()
                val property = (node as? ObjectNode)?.property(name)
                val anchor = property?.key ?: keyOf(node) ?: node
                diagnostic(
                    document, anchor.start, anchorEnd(anchor), "Property '$name' is not allowed here",
                    DiagnosticSeverity.Error, Codes.SCHEMA_ADDITIONAL, data = JsonObject().apply { addProperty("property", name); addProperty("pointer", pointer) },
                )
            }
            else -> {
                val anchor = if (node is ScalarNode) node else keyOf(node) ?: node
                diagnostic(document, anchor.start, anchorEnd(anchor), text.replaceFirstChar { it.uppercase() }, DiagnosticSeverity.Error, Codes.SCHEMA)
            }
        }
    }

    /** The key of the property holding [node], if any. */
    private fun keyOf(node: SyntaxNode): SyntaxNode? = (node.parent as? PropertyNode)?.key

    /** Containers are huge; anchor on their first line only. */
    private fun anchorEnd(node: SyntaxNode): Int = if (node is ScalarNode) node.end else node.start + 1

    private fun deprecations(document: ParsedDocument): List<Diagnostic> {
        val root = document.root ?: return emptyList()
        val json = document.json ?: return emptyList()
        val schema = document.spec.schemaUriOrNull?.let { SchemaStore.root(it) } ?: return emptyList()
        val result = mutableListOf<Diagnostic>()
        traverseWithSchemas(root, json, schema) { property, _, schemas ->
            if (schemas.any { it.node.get("deprecated")?.asBoolean() == true }) {
                result += diagnostic(document, property.key.start, property.key.end, "'${property.name}' is deprecated", DiagnosticSeverity.Hint, Codes.DEPRECATED)
                    .apply { tags = listOf(DiagnosticTag.Deprecated) }
            }
        }
        return result
    }

    // ---- references ----------------------------------------------------------------------------

    private suspend fun referenceDiagnostics(document: ParsedDocument): List<Diagnostic> = coroutineScope {
        val sites = Model.refSites(document)
        val malformed = referenceSyntax(document, sites)
        val checked = sites.filter { site -> malformed.none { it.first === site.value } }
            .map { site -> async { withTimeoutOrNull(REF_TIMEOUT_MILLIS) { referenceDiagnostics(document, site) }.orEmpty() } }
            .awaitAll()
            .flatten()
        malformed.map { it.second } + checked
    }

    /** Problems in how a `$ref` is written, reported instead of resolving it. */
    private fun referenceSyntax(document: ParsedDocument, sites: List<RefSite>): List<Pair<SyntaxNode, Diagnostic>> {
        val result = mutableListOf<Pair<SyntaxNode, Diagnostic>>()
        document.root?.walk { node ->
            if (node is PropertyNode && node.name == "\$ref" && node.parent is ObjectNode) {
                val value = node.value
                if (value != null && (value !is ScalarNode || value.value !is String)) {
                    result += value to diagnostic(document, node.key.start, node.key.end, "'\$ref' must be a string", DiagnosticSeverity.Error, Codes.REF_SYNTAX)
                }
            }
        }
        for (site in sites) {
            val raw = site.raw
            val hash = raw.indexOf('#')
            val message = when {
                raw.isBlank() -> "'\$ref' must not be empty"
                hash >= 0 && raw.length > hash + 1 && raw[hash + 1] != '/' ->
                    "The fragment of '\$raw' is not a JSON Pointer: it must start with '/', e.g. '${raw.substring(0, hash)}#/${raw.substring(hash + 1)}'"
                hash > 0 && raw[hash - 1] == '/' -> "'\$raw' names a directory: remove the '/' before '#'"
                else -> null
            } ?: continue
            result += site.value to diagnostic(document, site.value.start, site.value.end, message, DiagnosticSeverity.Error, Codes.REF_SYNTAX)
        }
        return result
    }

    private suspend fun referenceDiagnostics(document: ParsedDocument, site: RefSite): List<Diagnostic> {
        val value = site.value
        val start = value.start
        val end = value.end
        val raw = site.raw
        val resolution = try {
            context.references.resolve(document, raw)
        } catch (e: Exception) {
            log.debug("Resolving {} failed", raw, e)
            return emptyList()
        }
        return when (resolution) {
            is ReferenceResolution.Failed -> listOf(failure(document, start, end, raw, resolution.error))
            is ReferenceResolution.AwaitingAccessDecision -> listOf(
                diagnostic(
                    document, start, end,
                    "Remote reference to '${resolution.host}' is not resolved: the host is neither allowed nor denied",
                    DiagnosticSeverity.Information, Codes.REF_HOST_UNDECIDED,
                    data = JsonObject().apply { addProperty("host", resolution.host) },
                ),
            )
            is ReferenceResolution.Resolved -> compatibility(document, site, resolution)
            else -> emptyList()
        }
    }

    private fun failure(document: ParsedDocument, start: Int, end: Int, raw: String, error: ReferenceError): Diagnostic {
        val (severity, code) = when (error) {
            is ReferenceError.HostNotAllowed -> DiagnosticSeverity.Warning to Codes.REF_HOST_DENIED
            is ReferenceError.NetworkFailure, is ReferenceError.Timeout, is ReferenceError.HttpFailure ->
                DiagnosticSeverity.Warning to Codes.REF_UNRESOLVED
            is ReferenceError.CircularReference, is ReferenceError.DepthExceeded -> DiagnosticSeverity.Error to Codes.REF_CYCLE
            is ReferenceError.FragmentNotFound ->
                DiagnosticSeverity.Error to (if (raw.startsWith("#")) Codes.REF_LOCAL_MISSING else Codes.REF_UNRESOLVED)
            else -> DiagnosticSeverity.Error to Codes.REF_UNRESOLVED
        }
        val message = when (error) {
            is ReferenceError.FragmentNotFound -> buildString {
                append("Cannot resolve '").append(raw).append("': nothing at '").append(error.pointer).append('\'')
                if (error.availableKeys.isNotEmpty()) {
                    append(". Available at '").append(error.resolvedUpTo.ifEmpty { "/" }).append("': ")
                    append(error.availableKeys.take(10).joinToString())
                }
            }
            else -> error.presentableMessage
        }
        val data = JsonObject().apply {
            addProperty("ref", raw)
            if (error is ReferenceError.HostNotAllowed) addProperty("host", error.host)
        }
        return diagnostic(document, start, end, message, severity, code, data = data)
    }

    /** Format and kind compatibility of a resolved reference. */
    private suspend fun compatibility(document: ParsedDocument, site: RefSite, resolved: ReferenceResolution.Resolved): List<Diagnostic> {
        val result = mutableListOf<Diagnostic>()
        val value = site.value

        // Format: only references that leave this document are inlined from another format.
        val reference = runCatching { ReferenceUri.parse(site.raw) }.getOrNull()
        if (reference != null && reference.kind != ReferenceKind.LOCAL) {
            val firstDocument = resolved.hops.firstOrNull()?.let { context.references.documentAt(it.documentUri) }
            val referencedFormat = firstDocument?.format ?: resolved.document.format
            if (!RefKinds.canBeInlined(referencedFormat, document.format)) {
                result += diagnostic(
                    document, value.start, value.end,
                    "A ${document.format.name} document cannot reference ${referencedFormat.name} content: it cannot be inlined here",
                    DiagnosticSeverity.Warning, Codes.REF_FORMAT,
                )
            }
        }

        // Kind: a server reference must land on a server, and so on.
        val expected = RefKinds.expectedAt(site.holderPath, document.spec) ?: return result
        if (expected == ObjectKind.SCHEMA) return result
        val target = resolved.target ?: return result
        val targetDocument = context.references.documentAt(target.documentUri)
        val targetSpec = targetDocument?.spec?.takeIf { it != SpecKind.None } ?: document.spec
        val kinds = RefKinds.kindsAt(DocumentPath.ofJsonPointer(target.pointer), targetSpec)
        if (kinds.isNotEmpty()) {
            if (expected !in kinds) {
                result += diagnostic(
                    document, value.start, value.end,
                    "Expected ${expected.objectTitle}, but reference points to ${kinds.first().objectTitle}",
                    DiagnosticSeverity.Error, Codes.REF_KIND,
                    related = targetDocument?.let { relatedTarget(it, target.pointer, "Referenced ${kinds.first().title}") },
                )
            }
            return result
        }
        val schemaUri = RefKinds.schemaFor(expected, document.spec) ?: return result
        val content = resolved.content.tree ?: return result
        val problems = runCatching { SchemaStore.validator(schemaUri).validate(content) }.getOrNull().orEmpty()
            .filter { it.type != "additionalProperties" || !it.property.orEmpty().startsWith("x-") }
            .let { condense(content, it) }
        if (problems.isNotEmpty()) {
            val first = problems.first()
            result += diagnostic(
                document, value.start, value.end,
                "Referenced value is not a valid ${expected.objectTitle}: ${first.message.substringAfter(": ", first.message)}",
                DiagnosticSeverity.Error, Codes.REF_KIND,
                related = targetDocument?.let { relatedTarget(it, target.pointer, "Referenced value") },
            )
        }
        return result
    }

    private fun relatedTarget(target: ParsedDocument, pointer: String, message: String): List<DiagnosticRelatedInformation>? {
        val node = target.nodeAtPointer(pointer) ?: return null
        val anchor = (node.parent as? PropertyNode)?.key ?: node
        val uri = if (RemoteUris.isVirtual(target.uri)) target.uri else target.uri
        return listOf(DiagnosticRelatedInformation(Location(uri, target.range(anchor.start, if (anchor is ScalarNode) anchor.end else anchor.start + 1)), message))
    }

    private fun diagnostic(
        document: ParsedDocument,
        start: Int,
        end: Int,
        message: String,
        severity: DiagnosticSeverity,
        code: String,
        data: Any? = null,
        related: List<DiagnosticRelatedInformation>? = null,
    ): Diagnostic = Diagnostic(document.range(start, end), message, severity, SOURCE, code).also {
        it.data = data
        if (related != null) it.relatedInformation = related
    }

    companion object {
        const val SOURCE = "asyncapi"
        private const val REF_TIMEOUT_MILLIS = 20_000L
    }
}

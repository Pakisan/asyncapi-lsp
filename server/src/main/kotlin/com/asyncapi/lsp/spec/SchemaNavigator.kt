package com.asyncapi.lsp.spec

import com.asyncapi.lsp.documentpath.DocumentPath
import com.asyncapi.lsp.documentpath.PathSegment
import com.fasterxml.jackson.databind.JsonNode
import java.net.URI
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Walks the AsyncAPI JSON Schemas alongside a document.
 *
 * Given a path into a document, it answers "which schemas describe the value here?". It follows
 * `$ref`, merges `allOf`, keeps the `anyOf`/`oneOf` branches and `if`/`then`/`else` arms that the
 * actual value can match, and steps through `properties`, `patternProperties`,
 * `additionalProperties` and `items`. Completion, hover, semantic tokens and the reference kind
 * check are all built on it.
 */
object SchemaNavigator {

    private const val MAX_DEPTH = 40
    private val patterns = ConcurrentHashMap<String, Regex?>()

    /** Expanded schemas describing the value at [path] of [document]. */
    fun schemasAt(root: SchemaRef, path: DocumentPath, document: JsonNode?): List<SchemaRef> {
        var current = expand(root, document)
        var walked = DocumentPath.ROOT
        for (segment in path.segments) {
            walked = when (segment) {
                is PathSegment.Field -> walked.field(segment.name)
                is PathSegment.Index -> walked.element(segment.index)
            }
            val instance = document?.let { at(it, walked) }
            current = distinct(current.flatMap { child(it, segment) }.flatMap { expand(it, instance) })
            if (current.isEmpty()) break
        }
        return current
    }

    /** Resolves `$ref`/`allOf`/`anyOf`/`oneOf`/`if` into the flat list of schemas that apply to [instance]. */
    fun expand(schema: SchemaRef, instance: JsonNode?, depth: Int = 0): List<SchemaRef> {
        if (depth > MAX_DEPTH) return emptyList()
        val node = schema.node
        if (!node.isObject) return listOf(schema)
        val base = node.get("\$id")?.asText()?.let { runCatching { schema.base.resolve(it) }.getOrNull() } ?: schema.base
        val self = SchemaRef(node, base)
        val result = mutableListOf(self)

        node.get("\$ref")?.asText()?.let { ref ->
            result += expand(SchemaStore.resolveRef(ref, base), instance, depth + 1)
        }
        node.get("allOf")?.forEach { result += expand(SchemaRef(it, base), instance, depth + 1) }
        for (keyword in listOf("anyOf", "oneOf")) {
            val branches = node.get(keyword) ?: continue
            val all = branches.map { SchemaRef(it, base) }
            val matching = if (instance == null) all else all.filter { matches(it, instance, depth + 1) != false }
            (matching.ifEmpty { all }).forEach { result += expand(it, instance, depth + 1) }
        }
        node.get("if")?.let { condition ->
            val outcome = if (instance == null) null else matches(SchemaRef(condition, base), instance, depth + 1)
            if (outcome != false) node.get("then")?.let { result += expand(SchemaRef(it, base), instance, depth + 1) }
            if (outcome != true) node.get("else")?.let { result += expand(SchemaRef(it, base), instance, depth + 1) }
        }
        return result
    }

    /** Schemas (unexpanded) for one step into a value described by the already expanded [schema]. */
    fun child(schema: SchemaRef, segment: PathSegment): List<SchemaRef> {
        val node = schema.node
        if (!node.isObject) return if (schema.isTrue) listOf(schema) else emptyList()
        val base = schema.base
        return when (segment) {
            is PathSegment.Field -> {
                val name = segment.name
                node.get("properties")?.get(name)?.let { return listOf(SchemaRef(it, base)) }
                val byPattern = node.get("patternProperties")?.properties()
                    ?.filter { (pattern, _) -> regex(pattern)?.containsMatchIn(name) == true }
                    ?.map { SchemaRef(it.value, base) }
                    .orEmpty()
                if (byPattern.isNotEmpty()) return byPattern
                val additional = node.get("additionalProperties")
                if (additional != null && additional.isObject) listOf(SchemaRef(additional, base)) else emptyList()
            }
            is PathSegment.Index -> {
                val items = node.get("items") ?: return emptyList()
                when {
                    items.isArray -> listOfNotNull(
                        items.get(segment.index)?.let { SchemaRef(it, base) }
                            ?: node.get("additionalItems")?.takeIf { it.isObject }?.let { SchemaRef(it, base) },
                    )
                    else -> listOf(SchemaRef(items, base))
                }
            }
        }
    }

    /**
     * A small, forgiving validator used to choose between schema branches.
     * `false` means "certainly does not match", `null` means "cannot tell".
     */
    fun matches(schema: SchemaRef, instance: JsonNode, depth: Int = 0): Boolean? {
        if (depth > MAX_DEPTH) return null
        val node = schema.node
        if (node.isBoolean) return node.booleanValue()
        if (!node.isObject) return null
        val base = schema.base
        var unknown = false

        node.get("\$ref")?.asText()?.let { ref ->
            when (matches(SchemaStore.resolveRef(ref, base), instance, depth + 1)) {
                false -> return false
                null -> unknown = true
                true -> Unit
            }
        }
        node.get("type")?.let { type ->
            val types = if (type.isArray) type.map { it.asText() } else listOf(type.asText())
            if (types.none { typeMatches(it, instance) }) return false
        }
        node.get("const")?.let { if (it != instance) return false }
        node.get("enum")?.let { values -> if (values.none { it == instance }) return false }
        if (instance.isObject) {
            node.get("required")?.forEach { if (!instance.has(it.asText())) return false }
            val properties = node.get("properties")
            properties?.properties()?.forEach { (name, propertySchema) ->
                val value = instance.get(name) ?: return@forEach
                if (matches(SchemaRef(propertySchema, base), value, depth + 1) == false) return false
            }
            val additional = node.get("additionalProperties")
            if (additional != null && additional.isBoolean && !additional.booleanValue()) {
                val patternsNode = node.get("patternProperties")
                val extra = instance.fieldNames().asSequence().any { name ->
                    properties?.has(name) != true &&
                        patternsNode?.fieldNames()?.asSequence()?.none { regex(it)?.containsMatchIn(name) == true } != false
                }
                if (extra) return false
            }
        }
        node.get("not")?.let { if (matches(SchemaRef(it, base), instance, depth + 1) == true) return false }
        node.get("allOf")?.forEach {
            when (matches(SchemaRef(it, base), instance, depth + 1)) {
                false -> return false
                null -> unknown = true
                true -> Unit
            }
        }
        for (keyword in listOf("anyOf", "oneOf")) {
            val branches = node.get(keyword) ?: continue
            val outcomes = branches.map { matches(SchemaRef(it, base), instance, depth + 1) }
            if (outcomes.all { it == false }) return false
            if (outcomes.none { it == true }) unknown = true
        }
        node.get("if")?.let { condition ->
            val arm = when (matches(SchemaRef(condition, base), instance, depth + 1)) {
                true -> node.get("then")
                false -> node.get("else")
                null -> null.also { unknown = true }
            }
            if (arm != null && matches(SchemaRef(arm, base), instance, depth + 1) == false) return false
        }
        return if (unknown) null else true
    }

    private fun typeMatches(type: String, instance: JsonNode): Boolean = when (type) {
        "object" -> instance.isObject
        "array" -> instance.isArray
        "string" -> instance.isTextual
        "integer" -> instance.isIntegralNumber || (instance.isNumber && instance.asDouble() % 1.0 == 0.0)
        "number" -> instance.isNumber
        "boolean" -> instance.isBoolean
        "null" -> instance.isNull
        else -> true
    }

    fun regex(pattern: String): Regex? = patterns.getOrPut(pattern) {
        runCatching { Regex(pattern) }.getOrNull()
    }

    private fun at(document: JsonNode, path: DocumentPath): JsonNode? {
        var node: JsonNode? = document
        for (segment in path.segments) {
            node = when (segment) {
                is PathSegment.Field -> node?.get(segment.name)
                is PathSegment.Index -> node?.get(segment.index) ?: node?.get(segment.index.toString())
            }
            if (node == null) return null
        }
        return node
    }

    private fun distinct(schemas: List<SchemaRef>): List<SchemaRef> {
        val seen = IdentityHashMap<JsonNode, Boolean>()
        return schemas.filter { seen.put(it.node, true) == null }
    }
}

/** Facts about a value, gathered from every schema that applies to it. */
class SchemaFacts(val schemas: List<SchemaRef>) {

    val title: String? get() = firstText("title")
    val description: String? get() = firstText("description")
    val deprecated: Boolean get() = schemas.any { it.node.get("deprecated")?.asBoolean() == true }

    val types: Set<String>
        get() = schemas.flatMap { s ->
            val t = s.node.get("type") ?: return@flatMap emptyList()
            if (t.isArray) t.map { it.asText() } else listOf(t.asText())
        }.toSet()

    val required: Set<String>
        get() = schemas.flatMap { s -> s.node.get("required")?.map { it.asText() }.orEmpty() }.toSet()

    /** Declared property names, in schema order, each with the schemas describing it. */
    val properties: Map<String, List<SchemaRef>>
        get() {
            val result = LinkedHashMap<String, MutableList<SchemaRef>>()
            for (s in schemas) {
                s.node.get("properties")?.properties()?.forEach { (name, node) ->
                    result.getOrPut(name) { mutableListOf() } += SchemaRef(node, s.base)
                }
            }
            return result
        }

    val patternProperties: List<String>
        get() = schemas.flatMap { s -> s.node.get("patternProperties")?.fieldNames()?.asSequence()?.toList().orEmpty() }

    /** Literal values the schemas allow or suggest: const, enum, default, examples. */
    val values: List<JsonNode>
        get() = buildList {
            schemas.forEach { s -> s.node.get("const")?.let { add(it) } }
            schemas.forEach { s -> s.node.get("enum")?.forEach { add(it) } }
            schemas.forEach { s -> s.node.get("default")?.let { add(it) } }
        }.distinct()

    val examples: List<JsonNode>
        get() = schemas.flatMap { s -> s.node.get("examples")?.toList().orEmpty() }.filter { it.isValueNode }.distinct()

    /** The first schema with a title, i.e. the object schema ("AsyncAPI v3.0.0 - Server"). */
    val objectTitle: String? get() = schemas.firstNotNullOfOrNull { it.node.get("title")?.asText()?.takeIf { t -> " - " in t || t.startsWith("AsyncAPI") } }

    val schemaUri: URI? get() = schemas.firstOrNull { it.node.has("title") }?.base

    private fun firstText(field: String): String? =
        schemas.firstNotNullOfOrNull { it.node.get(field)?.takeIf { n -> n.isTextual }?.asText()?.takeIf { t -> t.isNotBlank() } }
}

/**
 * Visits every property of [root] once, with the expanded schemas of its value: one pass over the
 * document instead of a walk from the root for every node.
 */
fun traverseWithSchemas(
    root: com.asyncapi.lsp.syntax.SyntaxNode,
    rootJson: JsonNode,
    rootSchema: SchemaRef,
    /** (property, schemas of the object holding it, schemas of its value) */
    visitor: (com.asyncapi.lsp.syntax.PropertyNode, List<SchemaRef>, List<SchemaRef>) -> Unit,
) {
    fun descend(node: com.asyncapi.lsp.syntax.SyntaxNode, json: JsonNode?, schemas: List<SchemaRef>, depth: Int) {
        if (depth > 64 || schemas.isEmpty()) return
        when (val value = node.resolveAlias()) {
            is com.asyncapi.lsp.syntax.ObjectNode -> value.properties.forEach { property ->
                val childJson = json?.get(property.name)
                val childSchemas = schemas.flatMap { SchemaNavigator.child(it, PathSegment.Field(property.name)) }
                    .flatMap { SchemaNavigator.expand(it, childJson) }
                visitor(property, schemas, childSchemas)
                property.value?.let { descend(it, childJson, childSchemas, depth + 1) }
            }
            is com.asyncapi.lsp.syntax.ArrayNode -> value.items.forEachIndexed { index, item ->
                val childJson = json?.get(index)
                val childSchemas = schemas.flatMap { SchemaNavigator.child(it, PathSegment.Index(index)) }
                    .flatMap { SchemaNavigator.expand(it, childJson) }
                descend(item, childJson, childSchemas, depth + 1)
            }
            else -> Unit
        }
    }
    descend(root, rootJson, SchemaNavigator.expand(rootSchema, rootJson), 0)
}

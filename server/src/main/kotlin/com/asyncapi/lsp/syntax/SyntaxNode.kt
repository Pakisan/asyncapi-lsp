package com.asyncapi.lsp.syntax

import com.asyncapi.lsp.documentpath.DocumentPath
import com.asyncapi.lsp.documentpath.PathSegment
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import java.math.BigDecimal
import java.math.BigInteger

enum class ScalarKind { STRING, NUMBER, BOOLEAN, NULL }

/**
 * Position-aware tree shared by JSON and YAML documents.
 *
 * Offsets are UTF-16 indices into the document text; [start] is inclusive, [end] exclusive.
 */
sealed class SyntaxNode(val start: Int, var end: Int) {
    var parent: SyntaxNode? = null
        internal set

    abstract val children: List<SyntaxNode>

    fun contains(offset: Int, inclusiveEnd: Boolean = true): Boolean =
        offset >= start && (offset < end || (inclusiveEnd && offset == end))

    /** Path of the *value* this node stands for. A property and its key share the property's path. */
    val path: DocumentPath
        get() {
            val segments = ArrayDeque<PathSegment>()
            var node: SyntaxNode = this
            if (node is ScalarNode && node.parent is PropertyNode && (node.parent as PropertyNode).key === node) {
                node = node.parent!!
            }
            while (true) {
                val parent = node.parent ?: break
                when (parent) {
                    is PropertyNode -> Unit // value of a property: the property adds the segment
                    is ObjectNode -> if (node is PropertyNode) segments.addFirst(PathSegment.Field(node.name))
                    is ArrayNode -> segments.addFirst(PathSegment.Index(parent.items.indexOf(node)))
                    else -> Unit
                }
                node = parent
            }
            return DocumentPath(segments.toList())
        }

    /** The value node this node belongs to: property values for properties and keys, itself otherwise. */
    val valueNode: SyntaxNode?
        get() = when (this) {
            is PropertyNode -> value
            is ScalarNode -> if (isKey) (parent as PropertyNode).value else this
            else -> this
        }

    /** Deepest node whose span contains [offset]. */
    fun nodeAt(offset: Int, inclusiveEnd: Boolean = true): SyntaxNode? {
        if (!contains(offset, inclusiveEnd)) return null
        for (child in children) {
            child.nodeAt(offset, inclusiveEnd)?.let { return it }
        }
        return this
    }

    fun find(path: DocumentPath): SyntaxNode? {
        var node: SyntaxNode? = this.resolveAlias()
        for (segment in path.segments) {
            node = when (val current = node) {
                is ObjectNode -> when (segment) {
                    is PathSegment.Field -> current.property(segment.name)?.value
                    is PathSegment.Index -> current.property(segment.index.toString())?.value
                }
                is ArrayNode -> when (segment) {
                    is PathSegment.Index -> current.items.getOrNull(segment.index)
                    is PathSegment.Field -> segment.name.toIntOrNull()?.let { current.items.getOrNull(it) }
                }
                else -> null
            }?.resolveAlias()
            if (node == null) return null
        }
        return node
    }

    fun resolveAlias(): SyntaxNode = if (this is AliasNode) (target ?: this) else this

    fun toJsonNode(): JsonNode = toJson(this, 0)

    fun walk(visitor: (SyntaxNode) -> Unit) {
        visitor(this)
        children.forEach { it.walk(visitor) }
    }

    private companion object {
        private val factory = JsonNodeFactory.instance

        fun toJson(node: SyntaxNode?, depth: Int): JsonNode {
            if (node == null || depth > 512) return factory.nullNode()
            return when (node) {
                is ObjectNode -> factory.objectNode().also { json ->
                    node.properties.forEach { json.set<JsonNode>(it.name, toJson(it.value, depth + 1)) }
                }
                is ArrayNode -> factory.arrayNode().also { json ->
                    node.items.forEach { json.add(toJson(it, depth + 1)) }
                }
                is PropertyNode -> toJson(node.value, depth + 1)
                is AliasNode -> toJson(node.target, depth + 1)
                is ScalarNode -> when (val v = node.value) {
                    null -> factory.nullNode()
                    is String -> factory.textNode(v)
                    is Boolean -> factory.booleanNode(v)
                    is Int -> factory.numberNode(v)
                    is Long -> factory.numberNode(v)
                    is BigInteger -> factory.numberNode(v)
                    is Double -> factory.numberNode(v)
                    is BigDecimal -> factory.numberNode(v)
                    is Number -> factory.numberNode(v.toDouble())
                    else -> factory.textNode(v.toString())
                }
            }
        }
    }
}

class ObjectNode(start: Int, end: Int) : SyntaxNode(start, end) {
    val properties: MutableList<PropertyNode> = mutableListOf()
    /** `true` for JSON objects and YAML flow mappings. */
    var flow: Boolean = true
    override val children: List<SyntaxNode> get() = properties

    fun property(name: String): PropertyNode? = properties.lastOrNull { it.name == name }

    internal fun add(property: PropertyNode) {
        property.parent = this
        properties += property
    }
}

class PropertyNode(start: Int, end: Int, val key: ScalarNode) : SyntaxNode(start, end) {
    var value: SyntaxNode? = null
        internal set(v) {
            field = v
            v?.parent = this
        }
    /** Offset of the `:` separator, or -1 when it is missing. */
    var colonOffset: Int = -1

    init {
        key.parent = this
    }

    val name: String get() = key.value?.toString() ?: key.raw

    override val children: List<SyntaxNode> get() = listOfNotNull(key, value)
}

class ArrayNode(start: Int, end: Int) : SyntaxNode(start, end) {
    val items: MutableList<SyntaxNode> = mutableListOf()
    var flow: Boolean = true
    override val children: List<SyntaxNode> get() = items

    internal fun add(item: SyntaxNode) {
        item.parent = this
        items += item
    }
}

class ScalarNode(
    start: Int,
    end: Int,
    val value: Any?,
    val kind: ScalarKind,
    /** Source text of the scalar, quotes included. */
    val raw: String,
    val quoted: Boolean,
) : SyntaxNode(start, end) {
    override val children: List<SyntaxNode> get() = emptyList()

    val isKey: Boolean get() = (parent as? PropertyNode)?.key === this

    val stringValue: String? get() = value as? String

    /** Offsets of the scalar's content, quotes excluded. */
    val contentStart: Int get() = if (quoted && raw.isNotEmpty()) start + 1 else start
    val contentEnd: Int
        get() = if (quoted && raw.length >= 2 && raw.last() == raw.first()) end - 1 else end
}

/** A YAML alias (`*anchor`). [target] is the anchored node, when it is known. */
class AliasNode(start: Int, end: Int, val anchor: String) : SyntaxNode(start, end) {
    var target: SyntaxNode? = null
    override val children: List<SyntaxNode> get() = emptyList()
}

data class SyntaxProblem(val start: Int, val end: Int, val message: String)

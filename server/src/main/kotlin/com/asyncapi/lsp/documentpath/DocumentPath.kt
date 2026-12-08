// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.documentpath

/**
 * Location of a single element inside a JSON / YAML document, expressed as a
 * simplified JSON Path.
 *
 * ### Expression grammar
 *
 * ```
 * path            ::= '$'? step*
 * step            ::= '.' unquotedField          // $.info.title
 *                   | '[' index ']'              // $.tags[0]
 *                   | "['" quotedField "']"      // $.channels['user.signed.up']
 * unquotedField   ::= unquotedCharacter+
 * unquotedCharacter ::= letter | digit | '_' | '-' | '/' | '{' | '}' | '$'
 * index           ::= digit+
 * ```
 *
 * Examples:
 *
 * ```
 * $                                     the whole document
 * $.asyncapi                            a root level field
 * $.info.title                          a field of a nested object
 * $.servers.kafka.tags[0]               an element of an array
 * $.servers.kafka.tags[0].name          a field of an object stored in an array
 * $.channels['user.signed.up']          a field whose key contains a dot
 * ```
 *
 * ### Quoting
 *
 * A dot separates steps, so a key that itself contains a dot cannot be written in
 * the plain `.key` form and must be quoted: `$.channels['my.channel']`. The same
 * holds for keys containing `[`, `]`, `'` or whitespace. Everything else - and in
 * particular the whole character set allowed in an AsyncAPI channel address
 * (letters, digits, `_`, `-`, `/`, `{`, `}`, `$`) - can be written plainly.
 *
 * Callers that already hold the real key as a string should prefer [of] over
 * [parse]: the builder never interprets the text, so no quoting rule applies and
 * no key can be misread.
 *
 * ### Immutability
 *
 * A path is an immutable value. All "modifying" helpers ([field], [element],
 * [parent], [resolve]) return a new instance, which makes paths free to share
 * between threads and cheap to keep around.
 *
 * @since 4.11.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
data class DocumentPath(val segments: List<PathSegment>) {

    /** `true` for the path that addresses the document itself (`$`). */
    val isRoot: Boolean get() = segments.isEmpty()

    /** Last step of the path, or `null` when this is the root. */
    val lastSegment: PathSegment? get() = segments.lastOrNull()

    /**
     * Path of the container holding this element.
     *
     * The parent of the root is the root itself; asking a root path for its parent
     * is meaningless, and callers are expected to check [isRoot] first.
     */
    val parent: DocumentPath get() = if (isRoot) ROOT else DocumentPath(segments.dropLast(1))

    /** This path followed by the object field [name]. */
    fun field(name: String): DocumentPath = DocumentPath(segments + PathSegment.Field(name))

    /** This path followed by the array element at [index]. */
    fun element(index: Int): DocumentPath = DocumentPath(segments + PathSegment.Index(index))

    /**
     * This path followed by every step of [other].
     *
     * Used to rebase a path onto a prefix - for example when a processor is bound
     * to a fragment of a referenced document and every incoming path has to be
     * interpreted relative to that fragment.
     */
    fun resolve(other: DocumentPath): DocumentPath = DocumentPath(segments + other.segments)

    /**
     * Canonical expression for this path, always starting with `$` and quoting the
     * field names that need it. Round trips through [parse].
     */
    fun expression(): String = buildString {
        append(PathSyntax.ROOT_MARKER)
        segments.forEach { segment ->
            when (segment) {
                is PathSegment.Index -> append('[').append(segment.index).append(']')
                is PathSegment.Field ->
                    if (PathSyntax.canBeWrittenUnquoted(segment.name)) {
                        append(PathSyntax.FIELD_SEPARATOR).append(segment.name)
                    } else {
                        append("['").append(PathSyntax.escapeQuotedFieldName(segment.name)).append("']")
                    }
            }
        }
    }

    /**
     * This path written as the JSON Pointer a `$ref` fragment uses: `$.info.title` becomes
     * `/info/title`, and the root becomes the empty string.
     *
     * The inverse of [Companion.ofJsonPointer], and the reason it lives here rather than wherever a
     * pointer happens to be needed: the two escape `~` and `/` by the same rule, and a second copy
     * of that rule is a second chance to get it wrong.
     *
     * Round trips through [Companion.ofJsonPointer] for every path except one: a field whose name
     * is only digits comes back as an index, because JSON Pointer gives that spelling no other
     * reading. Anything walking a pointer has to allow for that in any case, since the document
     * decides which of the two a step meant.
     */
    fun asJsonPointer(): String = segments.joinToString("") { segment ->
        when (segment) {
            is PathSegment.Index -> "/${segment.index}"
            is PathSegment.Field -> "/" + segment.name.replace("~", "~0").replace("/", "~1")
        }
    }

    override fun toString(): String = expression()

    companion object {

        /** The document itself. */
        val ROOT = DocumentPath(emptyList())

        private val CANONICAL_INDEX = Regex("0|[1-9][0-9]{0,8}")

        /**
         * Builds a path from already known segments, without interpreting any text.
         *
         * This is the safe way to address a key that came from the document itself
         * (a channel address, a message name, a content type), because no quoting
         * or escaping rule is applied to it.
         */
        fun of(vararg segments: PathSegment): DocumentPath = DocumentPath(segments.toList())

        /** Convenience builder for a path made only of object field names. */
        fun ofFields(vararg fieldNames: String): DocumentPath =
            DocumentPath(fieldNames.map { PathSegment.Field(it) })

        /**
         * Parses a simplified JSON Path expression.
         *
         * @throws DocumentPathSyntaxException when [expression] does not follow the
         *         grammar documented on this class.
         */
        fun parse(expression: String): DocumentPath = DocumentPathParser(expression).parse()

        /** [parse] that answers `null` instead of throwing on a malformed expression. */
        fun parseOrNull(expression: String): DocumentPath? =
            runCatching { parse(expression) }.getOrNull()

        /**
         * Converts the fragment of a `$ref` into a path.
         *
         * A reference such as `./servers.json#/kafka/security/0` carries a JSON
         * Pointer after the `#`, which uses `/` as its separator and `~0` / `~1` as
         * escapes for `~` and `/`. A pointer step made only of digits is read as an
         * array index, following the JSON Pointer convention.
         *
         * Accepts the fragment with or without the leading `#`, and the whole
         * reference as well - everything before the `#` is ignored, since resolving
         * the referenced file is the caller's job.
         */
        fun ofJsonPointer(reference: String): DocumentPath {
            val fragment = reference.substringAfter('#', reference)
            // RFC 6901: every "/" starts a step and an empty step is a legal (empty) key. LSP fix:
            // the plugin dropped empty steps. "#/" stays the whole document, as AsyncAPI files use it.
            if (fragment.isEmpty() || fragment == "/") return ROOT
            val steps = fragment.removePrefix("/").split('/')
            return DocumentPath(
                steps.map { step ->
                    val unescaped = step.replace("~1", "/").replace("~0", "~")
                    // Only canonical array indices ("0", "12", never "007") are steps into arrays.
                    val index = if (CANONICAL_INDEX.matches(unescaped)) unescaped.toIntOrNull() else null
                    if (index != null) PathSegment.Index(index) else PathSegment.Field(unescaped)
                },
            )
        }

    }
}

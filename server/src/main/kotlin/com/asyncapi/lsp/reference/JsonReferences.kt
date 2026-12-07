// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference

import com.fasterxml.jackson.databind.JsonNode

/**
 * What makes a value a reference rather than the thing itself.
 *
 * A `$ref` fragment is a path, and **every value along that path may be either an object or a
 * reference to one**. `#/components/servers/kafka` may find `components` written out in full and
 * `servers` standing for another file; the answer to "what is `kafka`?" is the same either way, and
 * which of the two it took to get there is the document's business, not the reader's.
 *
 * The rule is stated once, here, because it is applied in two places that must never disagree:
 * while walking a path, by
 * [com.asyncapi.lsp.reference.fragment.JsonPointerFragmentExtractor], and on the value that
 * path arrives at, by [DefaultReferenceResolver].
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
object JsonReferences {

    /** The field that makes an object a reference. */
    const val FIELD: String = "${'$'}ref"

    /**
     * The reference [node] stands for, or `null` when it is an ordinary value.
     *
     * An object carrying a textual `$ref` is a reference, whether or not it carries anything else.
     * In the specifications this plugin serves - AsyncAPI, OpenAPI, OpenRPC, Arazzo - a Reference
     * Object holds nothing but its `$ref`, and where a sibling field is written anyway it is
     * ignored rather than merged into the target. A format that does merge siblings, as JSON Schema
     * 2019-09 onwards does, would need that merging added at the two call sites named above.
     */
    fun writtenIn(node: JsonNode?): String? {
        if (node == null || !node.isObject) return null

        val referenceField = node.get(FIELD) ?: return null

        return if (referenceField.isTextual) referenceField.textValue() else null
    }
}

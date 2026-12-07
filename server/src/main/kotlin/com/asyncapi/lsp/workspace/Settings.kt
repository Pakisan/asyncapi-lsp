package com.asyncapi.lsp.workspace

import com.google.gson.JsonElement
import com.google.gson.JsonObject

/**
 * User settings, read from the `asyncapi` configuration section (`workspace/configuration`),
 * from `initializationOptions`, or pushed with `workspace/didChangeConfiguration`.
 */
data class Settings(
    val validate: Boolean = true,
    val diagnosticsDelayMillis: Long = 250,
    val allowedHosts: Set<String> = emptySet(),
    val deniedHosts: Set<String> = emptySet(),
    val inlayReferenceTargets: Boolean = true,
    val inlayServerVariables: Boolean = true,
    val inlayContentTypes: Boolean = true,
    val codeLens: Boolean = true,
    val formatSortKeys: Boolean = false,
    val workspaceScan: Boolean = true,
    val maxIndexedFiles: Int = 5000,
) {
    companion object {
        /** Accepts the `asyncapi` section itself, or an object with an `asyncapi` member. */
        fun from(element: JsonElement?, fallback: Settings = Settings()): Settings {
            var obj = element?.takeIf { it.isJsonObject }?.asJsonObject ?: return fallback
            obj.get("asyncapi")?.takeIf { it.isJsonObject }?.let { obj = it.asJsonObject }
            return Settings(
                validate = obj.bool("validate.enable") ?: fallback.validate,
                diagnosticsDelayMillis = obj.long("validate.delay") ?: fallback.diagnosticsDelayMillis,
                allowedHosts = obj.strings("references.remote.allowedHosts") ?: fallback.allowedHosts,
                deniedHosts = obj.strings("references.remote.deniedHosts") ?: fallback.deniedHosts,
                inlayReferenceTargets = obj.bool("inlayHints.referenceTargets") ?: fallback.inlayReferenceTargets,
                inlayServerVariables = obj.bool("inlayHints.serverVariables") ?: fallback.inlayServerVariables,
                inlayContentTypes = obj.bool("inlayHints.contentTypes") ?: fallback.inlayContentTypes,
                codeLens = obj.bool("codeLens.enable") ?: fallback.codeLens,
                formatSortKeys = obj.bool("format.sortKeys") ?: fallback.formatSortKeys,
                workspaceScan = obj.bool("workspace.scan") ?: fallback.workspaceScan,
                maxIndexedFiles = obj.long("workspace.maxFiles")?.toInt() ?: fallback.maxIndexedFiles,
            )
        }

        /** Reads `a.b.c` both as nested objects and as a flat dotted key. */
        private fun JsonObject.lookup(path: String): JsonElement? {
            get(path)?.let { return it }
            var current: JsonElement = this
            for (part in path.split('.')) {
                current = current.takeIf { it.isJsonObject }?.asJsonObject?.get(part) ?: return null
            }
            return current
        }

        private fun JsonObject.bool(path: String): Boolean? =
            lookup(path)?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive?.let { if (it.isBoolean) it.asBoolean else null }

        private fun JsonObject.long(path: String): Long? =
            lookup(path)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asLong

        private fun JsonObject.strings(path: String): Set<String>? =
            lookup(path)?.takeIf { it.isJsonArray }?.asJsonArray
                ?.mapNotNull { e -> e.takeIf { it.isJsonPrimitive }?.asString?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } }
                ?.toSet()
    }
}

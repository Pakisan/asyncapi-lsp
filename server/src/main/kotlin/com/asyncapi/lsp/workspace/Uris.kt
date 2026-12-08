package com.asyncapi.lsp.workspace

import com.asyncapi.lsp.reference.lsp.RemoteUris
import java.net.URI
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Clients spell the same file in different ways (`file:///c%3A/x`, `file:/C:/x`, …).
 * [key] gives one canonical spelling to index by.
 */
object Uris {

    fun toUri(uri: String): URI = try {
        RemoteUris.toRemote(uri) ?: URI(uri)
    } catch (_: Exception) {
        Paths.get(uri).toUri()
    }

    fun key(uri: String): String = key(toUri(uri))

    fun key(uri: URI): String {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            return try {
                Paths.get(uri).toAbsolutePath().normalize().toUri().toString()
            } catch (_: Exception) {
                uri.normalize().toString()
            }
        }
        return uri.normalize().toString()
    }

    fun pathOf(uri: String): Path? = pathOf(toUri(uri))

    fun pathOf(uri: URI): Path? =
        if (uri.scheme.equals("file", ignoreCase = true)) runCatching { Paths.get(uri) }.getOrNull() else null

    fun fromPath(path: Path): String = path.toAbsolutePath().normalize().toUri().toString()

    fun isFile(uri: String): Boolean = uri.startsWith("file:", ignoreCase = true)
}

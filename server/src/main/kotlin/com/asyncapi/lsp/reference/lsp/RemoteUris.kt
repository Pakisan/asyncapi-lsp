package com.asyncapi.lsp.reference.lsp

import java.net.URI

/**
 * Remote documents are shown to clients under a virtual, read-only scheme, so that an editor which
 * cannot open `https:` URIs can still navigate into them:
 *
 * `https://example.com/specs/a.yaml?x=1` <-> `asyncapi-remote:/https/example.com/specs/a.yaml?x=1`
 *
 * The client fetches the text with the `asyncapi/remoteContent` request.
 */
object RemoteUris {
    const val SCHEME = "asyncapi-remote"

    fun isRemote(uri: URI): Boolean = uri.scheme.equals("http", true) || uri.scheme.equals("https", true)

    fun isVirtual(uri: String): Boolean = uri.startsWith("$SCHEME:", ignoreCase = true)

    fun toVirtual(remote: URI): String = buildString {
        append(SCHEME).append(":/").append(remote.scheme.lowercase()).append('/')
        append(remote.rawAuthority)
        append(remote.rawPath ?: "")
        remote.rawQuery?.let { append('?').append(it) }
    }

    fun toRemote(virtual: String): URI? {
        if (!isVirtual(virtual)) return null
        val rest = virtual.substring(SCHEME.length + 1).trimStart('/')
        val scheme = rest.substringBefore('/')
        if (scheme != "http" && scheme != "https") return null
        return runCatching { URI("$scheme://${rest.substringAfter('/')}") }.getOrNull()
    }

    /** What to show the client for a document URI used by the reference engine. */
    fun forClient(uri: URI): String = if (isRemote(uri)) toVirtual(uri) else uri.toString()
}

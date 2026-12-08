// Copied from jasyncapi-idea-plugin@874a90b7 (com.asyncapi.plugin.idea). Keep in sync manually.
package com.asyncapi.lsp.reference

/**
 * The three shapes a `$ref` can take, and the only thing that decides which
 * [com.asyncapi.lsp.reference.source.ContentSource] will be asked to load it.
 *
 * The kind is decided once, while parsing the reference text into a [ReferenceUri], and never
 * re-derived afterwards. Every later stage of the resolution chain reads it instead of looking at
 * the reference text again, which is what keeps the "is this a file or a URL?" decision in exactly
 * one place.
 *
 * @since 4.12.0
 * @author Pavel Bodiachevskii <pavelbodyachevskiy@gmail.com>
 */
enum class ReferenceKind {

    /**
     * Points inside the document that contains the reference, for example
     * `#/components/messages/myMessage`.
     *
     * The reference has no location part - only a fragment - so nothing is loaded and the
     * document already held by the caller is addressed directly.
     */
    LOCAL,

    /**
     * Points at another file on the local filesystem.
     *
     * Covers every way a file can be named in a specification:
     * an absolute path (`/opt/schemas/message.yaml`), a relative path (`./message.json`,
     * `../shared/message.yaml`, `message.avsc`), a Windows path (`C:\schemas\message.yaml`) and a
     * `file:` URI (`file:///opt/schemas/message.yaml`).
     */
    FILE,

    /**
     * Points at a document served over `http` or `https`, for example
     * `https://mycatalog.lo/components.json#/messages/myMessage`.
     *
     * Loading one of these is the only case that leaves the machine, so it is also the only case
     * gated by [com.asyncapi.lsp.reference.policy.RemoteAccessPolicy].
     */
    REMOTE,
    ;

    /**
     * `true` when resolving a reference of this kind needs a document other than the one the
     * reference was written in.
     *
     * Used to decide whether the resolution chain has to load anything at all before it can
     * address the fragment.
     */
    val requiresLoading: Boolean
        get() = this != LOCAL
}

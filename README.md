# AsyncAPI LSP(Language Server Protocol)

A language server for [AsyncAPI](https://www.asyncapi.com) documents: validation, completion and `$ref` navigation in
your editor.

## More from the same author

- **[AsyncAPI plugin for JetBrains IDEs](https://plugins.jetbrains.com/plugin/15673-asyncapi)**: an AsyncAPI studio in
  IntelliJ IDEA, WebStorm, PyCharm, GoLand and the other JetBrains IDEs. This server has feature parity with its editor
  support. Beyond that, the plugin previews what a live **Kafka**, **Pulsar**, **Amazon SNS** or **Amazon SQS**
  connection holds and exports it as AsyncAPI, and it integrates with **Spring Messaging**: it discovers message
  handlers, listeners and senders in your code and exports them as AsyncAPI documents.
- **[Kurkik](https://github.com/Pakisan/kurkik-app)**: catches API drift before your consumers do. It reads your
  on-premise or cloud brokers (**Kafka**, **Pulsar**, **Amazon SNS** and **SQS**), writes what it finds as AsyncAPI, and
  proposes the fix. Browse brokers in a terminal UI (ACLs, schemas, consumer groups, Pulsar sinks and sources), diff an
  AsyncAPI document against what actually runs, and sync one document to dev, staging and prod with a plan you approve.

## Install

The server is a Java 21 jar (`asyncapi-lsp-server-<version>.jar` on the
[GitHub releases](https://github.com/Pakisan/asyncapi-lsp/releases), with SHA-256 checksums and PGP signatures:
[verifying downloads](docs/verifying-downloads.md)). Pick your client:

| client | how | guide |
|--------|-----|-------|
| Visual Studio Code | extension (jar bundled) | [docs/clients/vscode.md](docs/clients/vscode.md) |
| Cursor | the VS Code extension, from a VSIX or Open VSX | [docs/clients/cursor.md](docs/clients/cursor.md) |
| Qoder | the VS Code extension, from a VSIX | [docs/clients/qoder.md](docs/clients/qoder.md) |
| Zed | extension (downloads the jar), or extension + manual config | [docs/clients/zed.md](docs/clients/zed.md) |
| Sublime Text | LSP package, custom client | [docs/clients/sublime-text.md](docs/clients/sublime-text.md) |
| Claude Code | plugin from this repository's marketplace | [docs/clients/claude-code.md](docs/clients/claude-code.md) |
| JetBrains Air / Junie | not supported by those agents; alternatives | [docs/clients/jetbrains-ai.md](docs/clients/jetbrains-ai.md) |
| JetBrains IDEs | the AsyncAPI plugin from the JetBrains Marketplace | |
| Any other LSP client | `java -jar asyncapi-lsp-server-<version>.jar` over stdio | |

Claude Code, in one step: `/plugin install asyncapi-lsp --marketplace Pakisan/asyncapi-lsp`.

For contributors: [Building](docs/building.md) · [Development](docs/development.md) · [Releasing](docs/releasing.md).

## Server

A Kotlin language server ([lsp4j](https://github.com/eclipse-lsp4j/lsp4j) 1.0.0, LSP 3.18) for AsyncAPI documents and
component files, in JSON and YAML.

What it recognises:

| file | example | validated against |
|------|---------|-------------------|
| AsyncAPI document | `asyncapi: 3.0.0` | 2.0.0-rc1, 2.0.0-rc2, 2.0.0 … 2.6.0, 3.0.0, 3.1.0 |
| Component file | `x-asyncapi-channel: 3.0.0` | server, server-variable, channel, channel-message, channel-message-correlation-id, channel-message-trait, channel-operation, channel-operation-trait, channel-operation-reply, channel-operation-reply-address, channel-parameter (3.0.0, 3.1.0) |
| Any other JSON/YAML | | not validated, but navigable when referenced |

Schemas come from [spec-json-schemas](https://github.com/asyncapi/spec-json-schemas) `draft-07` and are bundled in the
jar; nothing is fetched at runtime. The source commit is recorded in `server/src/main/resources/schemas/SOURCE`;
refresh with `./gradlew syncSchemas -PspecJsonSchemas=/path/to/spec-json-schemas`.

References (`$ref`) are resolved in the document, across files, from remote hosts and through mixed chains of those. On top
of resolving, the server checks:

- **format compatibility**: JSON → JSON ✅, YAML → YAML ✅, JSON → YAML ✅, YAML → JSON ❌ (a JSON document cannot inline YAML);
- **kind compatibility**: a reference where a Server Object is expected must land on a Server Object, not a Channel Object;
- **remote hosts**: fetched only from hosts you allow (`asyncapi.references.remote.allowedHosts`, or the quick fix).

LSP features:

| feature | behaviour |
|---------|-----------|
| [Diagnostics](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#textDocument_publishDiagnostics) | Syntax errors, JSON Schema validation with exact ranges, spec rules (undefined parameters/variables, duplicate tags/ids, key names, `channel.servers`, operation channel/messages), `$ref` errors. Pull (`textDocument/diagnostic`) when the client supports it. |
| [Completion](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#textDocument_completion) | Keys and values from the spec JSON Schemas, snippets for required children, `asyncapi` and component versions, `$ref` values (local components of the expected kind, files, pointers into files), `{parameter}` names. |
| [Hover](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#textDocument_hover) | Docs of the key under the caret (schema description, type, required, deprecated, link to the spec); reference preview of a `$ref` target. |
| [Signature help](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#textDocument_signatureHelp) | Parameters and server variables inside `address`, `host`, `pathname`, `url`. |
| [Go to definition](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#textDocument_definition) | `$ref` to the final target (local, file, remote, mixed chains); `{parameter}` to its declaration; v2 security requirement to its scheme. |
| [Go to declaration](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#textDocument_declaration) | `$ref` to its first hop, to step through chains. |
| [Go to type definition](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#textDocument_typeDefinition) | Message → payload/headers, operation → channel/messages, channel → messages; any key → its JSON Schema (read-only `asyncapi-schema:` document). |
| [Find references](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#textDocument_references) | Every `$ref` to an object, across the workspace. |
| [Find implementations](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#textDocument_implementation) | Channel → operations using it, message → operations sending/receiving it, trait → objects applying it. |
| [Highlight](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#textDocument_documentHighlight) | References to the same target, `{parameter}` occurrences. |
| [Document symbols](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#textDocument_documentSymbol) | Outline of info/servers/channels/operations/components. |
| [Workspace symbols](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#workspace_symbol) | Servers, channels, operations, messages and components of every indexed file. |
| [Semantic tokens](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#textDocument_semanticTokens) | Spec keys, extensions, user-named map keys, `$ref`s, `{parameters}`, deprecated keys; full, delta and range. |
| [Formatting](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#textDocument_formatting) | JSON reprinted from the tree (optional spec-order key sorting), YAML re-indented keeping comments; range and on-type (`}` `]`) formatting. |
| [Rename](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#textDocument_rename) | Components, servers, channels, operations, messages and `{parameters}`, rewriting every `$ref` in the workspace; file renames rewrite relative `$ref`s (`workspace/willRenameFiles`). |
| [Folding](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#textDocument_foldingRange) | Objects, arrays, multi-line scalars, comment blocks, with collapsed text. |
| [Smart select](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#textDocument_selectionRange) | Scalar → property → object → … . |
| [Code actions](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#textDocument_codeAction) | Add missing property, did-you-mean / remove unknown property, change version, create missing local `$ref` target, allow/deny remote host, convert YAML reference to JSON; inline `$ref`, extract to `components`, extract to a component file; convert JSON ↔ YAML, sort keys. |
| [Code lens](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#textDocument_codeLens) | "N references" and "N operations" above components. |
| [Type hierarchy](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#textDocument_prepareTypeHierarchy) | Messages/operations and the traits they apply. |
| [Inlay hints](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#textDocument_inlayHint) | What a `$ref` points to, server variable defaults, inherited `contentType`. |
| [Document links](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#textDocument_documentLink) | `$ref` files (with position) and remote documents, URL fields. |
| [Virtual documents](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#workspace_textDocumentContent) | Remote `$ref` targets (`asyncapi-remote:`) and bundled JSON Schemas (`asyncapi-schema:`); `asyncapi/remoteContent` for clients before LSP 3.18. |

### Build and run

```bash
cd server && ./gradlew build shadowJar   # -> server/build/libs/asyncapi-lsp-server.jar
```

More in [docs/building.md](docs/building.md).

```bash
java -jar server/build/libs/asyncapi-lsp-server.jar              # stdio, what editors use
java -jar server/build/libs/asyncapi-lsp-server.jar --port 5007  # TCP on localhost, for debugging
java -jar server/build/libs/asyncapi-lsp-server.jar --version
```

Logs go to stderr (`-Dasyncapi.lsp.log.level=debug` for more). Tests include the
[AsyncAPI TCK](https://github.com/asyncapi/tck) and the specification's examples when checked out next to this repository
(`-Dasyncapi.tck=…`, `-Dasyncapi.spec=…`).

### Settings (`asyncapi` section)

| key | default | meaning |
|-----|---------|---------|
| `validate.enable` | `true` | validate documents |
| `validate.delay` | `250` | ms to wait after an edit |
| `references.remote.allowedHosts` / `deniedHosts` | `[]` | hosts remote `$ref`s may / may not be fetched from (`*` = all) |
| `inlayHints.referenceTargets` / `serverVariables` / `contentTypes` | `true` | inlay hint kinds |
| `codeLens.enable` | `true` | reference and operation counts |
| `format.sortKeys` | `false` | sort JSON keys in spec order when formatting |
| `workspace.scan` / `workspace.maxFiles` | `true` / `5000` | workspace indexing |

## Editors

- [Visual Studio Code](https://code.visualstudio.com) (`vscode-extension`): starts `java -jar` over stdio. `npm install && npm run copy-server && npm run compile`,
  then run the extension. Settings: `asyncapi.java.home`, `asyncapi.server.path`, `asyncapi.server.vmArgs`,
  `asyncapi.server.port` (attach to a `--port` server), `asyncapi.trace.server`, plus the server settings above.
- [Zed](https://zed.dev) (`zed-extension`): JSON and YAML. Downloads `asyncapi-lsp-server-<version>.jar` from the GitHub
  releases and runs it with `java -jar`, or runs what `lsp.asyncapi-language-server.binary` says; server settings go in
  `lsp.asyncapi-language-server.settings`.
- [Claude Code](https://code.claude.com) (`claude-plugin`, marketplace in `.claude-plugin/`): see
  [docs/clients/claude-code.md](docs/clients/claude-code.md).
- Any LSP client: run the jar over stdio. See the [Install](#install) table.

## License

[Apache-2.0](LICENSE)

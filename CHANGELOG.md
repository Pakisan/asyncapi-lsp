# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [1.0.0-rc.1] - 2026-12-08

The first release candidate, and the first published release: a complete rewrite of the server in Kotlin, three
editor integrations, and signed release artifacts.

### Added

- **Documents.** AsyncAPI 2.0.0-rc1, 2.0.0-rc2, 2.0.0 to 2.6.0, 3.0.0 and 3.1.0, in JSON and YAML. Component files
  (`x-asyncapi-channel: 3.0.0`, and the server, server-variable, channel-message, channel-operation, channel-parameter
  and related kinds) are recognised and validated for 3.0.0 and 3.1.0. Any other JSON or YAML file is left alone, but
  can be navigated to when a document references it.
- **Validation.** Syntax errors, JSON Schema validation with exact ranges (the AsyncAPI
  [spec-json-schemas](https://github.com/asyncapi/spec-json-schemas) are bundled, nothing is fetched at run time) and
  specification rules that a schema cannot express: undefined parameters and server variables, duplicate tags and
  ids, key names, `channel.servers`, operation channels and messages.
- **`$ref` resolution** within a document, across files, from remote hosts and through chains that mix them. Errors
  are reported for references that cannot be resolved, for a JSON document that references YAML (it cannot inline it),
  and for a reference that lands on the wrong kind of object (for example a channel where a server is expected).
  Remote references are fetched only from hosts you allow with `asyncapi.references.remote.allowedHosts`, or with the
  quick fix that offers it.
- **Language Server Protocol 3.18 features** ([lsp4j](https://github.com/eclipse-lsp4j/lsp4j) 1.0.0): diagnostics
  (pushed, and pulled when the client asks), completion, hover (with a preview of a `$ref` target), signature help,
  go to definition, declaration, type definition and implementation, find references, document highlight, document and
  workspace symbols, semantic tokens, formatting (document, range and on-type), rename (including `{parameters}`, with
  every `$ref` in the workspace rewritten, and `$ref` updates when files are renamed), folding, smart select, code
  actions, code lens, type hierarchy, inlay hints, document links, and virtual documents for remote `$ref` targets and
  the bundled schemas.
- **Code actions**: add a missing property, replace or remove an unknown property, change the version, create a
  missing local `$ref` target, allow or deny a remote host, inline a `$ref`, extract to `components` or to a component
  file, convert between JSON and YAML, sort keys.
- **Settings** under `asyncapi`: validation on/off and delay, remote host allow and deny lists, inlay hint kinds, code
  lens, key sorting when formatting, workspace scanning and its file limit.
- **Command line**: `--version`, `--port <n>` to serve over TCP on localhost for debugging, stdio by default. Logs go
  to stderr.
- **Visual Studio Code extension** that runs the bundled server over stdio (`java -jar`, Java 21 or newer), with
  `asyncapi.*` settings for the Java home, the server jar, JVM arguments and tracing. It works in Cursor and Qoder too.
- **Zed extension** that downloads `asyncapi-lsp-server-<version>.jar` from the GitHub releases and runs it, or runs the
  command you configure.
- **Claude Code plugin** and plugin marketplace in this repository: the launcher downloads the matching server release,
  checks it against the release checksums, and registers the server for `.json`, `.yaml` and `.yml` files.
- **Releases** published with [JReleaser](https://jreleaser.org) on GitHub: the server jar, the VS Code extension
  (`.vsix`), a `checksums_sha256.txt` and an armored PGP signature (`.asc`) for every file. Versions such as `-rc.N`
  are marked as pre-releases. See [Verifying downloads](docs/verifying-downloads.md).
- **Documentation**: setup guides for [VS Code](docs/clients/vscode.md), [Cursor](docs/clients/cursor.md),
  [Qoder](docs/clients/qoder.md), [Zed](docs/clients/zed.md), [Sublime Text](docs/clients/sublime-text.md),
  [Claude Code](docs/clients/claude-code.md) and [JetBrains Air and Junie](docs/clients/jetbrains-ai.md), plus
  [building](docs/building.md), [development](docs/development.md) and [releasing](docs/releasing.md).
- Continuous integration that builds and tests the server and the clients.
- The [Apache-2.0](LICENSE) license, in the repository root and in the VS Code and Zed extensions.

### Changed

- The server is rewritten in Kotlin (JVM 21) with fault-tolerant JSON and YAML parsers that report exact positions. It
  reaches feature parity with the AsyncAPI plugin for JetBrains IDEs, whose `$ref` engine it is built on.
- The Zed extension serves YAML (`.yml` too) as well as JSON, and no longer needs a manually built server.
- The server speaks over stdio by default; TCP is opt-in with `--port`.
- Validation uses the specification's published JSON Schemas for every supported version instead of one bundled
  AsyncAPI schema.

### Removed

- The Java prototype of the server: basic diagnostics, completion and hover, with a single bundled AsyncAPI schema.
- The prototype VS Code client, which could only connect to an already running server over TCP (a `serverPort`
  setting). The new extension starts the server itself; connecting to a `--port` server remains available for
  debugging through `asyncapi.server.port`.

[Unreleased]: https://github.com/Pakisan/asyncapi-lsp/compare/v1.0.0-rc.1...HEAD
[1.0.0-rc.1]: https://github.com/Pakisan/asyncapi-lsp/releases/tag/v1.0.0-rc.1

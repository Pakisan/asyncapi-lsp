# Zed

The `asyncapi` extension registers the language server `asyncapi-language-server` for JSON and YAML files and runs it
with `java -jar`. There are two ways to set it up:

- **(a) the extension as published**: it downloads the server jar from the GitHub releases by itself;
- **(b) the extension plus manual configuration**: you choose the `java` and the jar (your own build, a jar you
  downloaded, extra JVM options).

Zed adds language servers only through extensions. Its settings can configure, override or disable a server that an
extension (or Zed) registered, but cannot declare a new one. So the extension is needed in both cases; (b) only replaces
the command it runs.

## Prerequisites

- Java 21 or newer on `PATH` (`java -version`), unless you give a full path in (b).
- Network access to `github.com` the first time, for (a).

## (a) Install the extension

1. Command palette → **zed: extensions** (or Zed menu → Extensions).
2. Search for **AsyncAPI** and click **Install**.

   Until the extension is listed in Zed's registry, install it from a clone of this repository instead:
   **zed: install dev extension** → select the `zed-extension/` directory (needs Rust from
   [rustup](https://rustup.rs); see [Development](../development.md#zed)).
3. Open an AsyncAPI file. On first start the extension looks up the newest release of
   [Pakisan/asyncapi-lsp](https://github.com/Pakisan/asyncapi-lsp/releases) (stable or pre-release), downloads
   `asyncapi-lsp-server-<version>.jar` into its working directory and starts it. Later starts reuse it; a newer release
   is downloaded when it appears. Offline, the jar downloaded last is used.

## (b) Manual configuration

In `settings.json` (command palette → **zed: open settings**; or `.zed/settings.json` in a project):

```json
{
  "lsp": {
    "asyncapi-language-server": {
      "binary": {
        "path": "/path/to/jdk-21/bin/java",
        "arguments": ["-Xmx512m", "-jar", "/path/to/asyncapi-lsp-server.jar"],
        "env": { "JAVA_TOOL_OPTIONS": "-Dasyncapi.lsp.log.level=debug" }
      }
    }
  }
}
```

- `binary.path` replaces the command entirely: give `java` (or a full path to it) and put `-jar <jar>` in `arguments`.
  Nothing is downloaded.
- `binary.arguments` *without* a `path` are JVM options placed before `-jar <downloaded jar>`, for example
  `"arguments": ["-Xmx512m"]`.
- `binary.env` sets environment variables for the server.

Get a jar from the [GitHub releases](https://github.com/Pakisan/asyncapi-lsp/releases)
([verify it](../verifying-downloads.md)), or build one ([Building](../building.md)).

## Server settings

Server settings go under `lsp.asyncapi-language-server.settings`, with or without the `asyncapi` wrapper:

```json
{
  "lsp": {
    "asyncapi-language-server": {
      "settings": {
        "asyncapi": {
          "validate": { "delay": 500 },
          "references": { "remote": { "allowedHosts": ["raw.githubusercontent.com"] } },
          "format": { "sortKeys": true }
        }
      }
    }
  }
}
```

The keys are those of the [VS Code settings](vscode.md#settings) without the `asyncapi.` prefix and without the
client-only ones (`java.home`, `server.*`, `trace.server`). Dotted keys such as `"validate.delay": 500` work too.

## Language association

The server runs for JSON and YAML alongside Zed's own JSON and YAML servers; it only reports on AsyncAPI documents and
component files. To change the order or turn it off for a language, list servers per language (`"..."` stands for the
other registered servers, `!name` disables one):

```json
{
  "languages": {
    "YAML": { "language_servers": ["asyncapi-language-server", "..."] },
    "JSON": { "language_servers": ["!asyncapi-language-server", "..."] }
  }
}
```

## Verify

Open an AsyncAPI file (see [VS Code → Verify](vscode.md#verify) for one). Hovering `asyncapi` shows its documentation; a
mistake shows a diagnostic. The status bar's language server menu lists **asyncapi-language-server**.

## Troubleshooting

- **"`java` (21+) was not found on PATH"**: install Java 21+, or set `binary.path` as in (b). Zed may not see the
  `PATH` of your shell profile when started from the Dock; start it from a terminal (`zed`) or use a full path.
- **Download fails**: behind a proxy or offline, download the jar yourself and use (b).
- **Logs**: **zed: open log**; the server's stderr is there. `zed --foreground` from a terminal shows more.
  **dev: open language server logs** shows the protocol.
- **Restart the server**: **editor: restart language server**.

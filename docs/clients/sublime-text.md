# Sublime Text

Sublime Text talks to language servers through the [LSP](https://lsp.sublimetext.io) package. There is no helper
package (`LSP-asyncapi`) for this server, so you add it as a custom client: a command, the files it handles, and its
settings.

## Prerequisites

- Sublime Text 4.
- Java 21 or newer (`java -version`).
- The server jar: download `asyncapi-lsp-server-<version>.jar` from the
  [GitHub releases](https://github.com/Pakisan/asyncapi-lsp/releases) ([verify it](../verifying-downloads.md)), or
  build one ([Building](../building.md)). Put it somewhere stable, for example `~/.local/share/asyncapi-lsp/`.

## Install the LSP package

Command palette → **Package Control: Install Package** → **LSP**.

The built-in JSON and YAML syntaxes are enough; no extra syntax package is needed.

## Add the server

Command palette → **Preferences: LSP Server Configurations** (or Preferences → Package Settings → LSP → Servers). This
opens `Packages/User/LanguageServers.sublime-settings`, where each top-level key is a server:

```json
{
  "asyncapi": {
    "enabled": true,
    "command": ["java", "-jar", "/absolute/path/to/asyncapi-lsp-server-<version>.jar"],
    "selector": "source.json | source.yaml",
    "settings": {
      "asyncapi": {
        "validate": { "delay": 500 },
        "references": { "remote": { "allowedHosts": ["raw.githubusercontent.com"] } }
      }
    }
  }
}
```

- `command` is an array: the program and its arguments. Use a full path to `java` if Sublime does not see your
  shell's `PATH`, and add JVM options before `-jar` (for example `"-Xmx512m"`).
- `selector` picks the files by scope; `source.json | source.yaml` covers JSON and YAML files. The server ignores files
  that are not AsyncAPI documents or component files.
- `settings` is what the server reads from its `asyncapi` section; the keys are those of the
  [VS Code settings](vscode.md#settings) without the `asyncapi.` prefix and the client-only ones (`java.home`,
  `server.*`, `trace.server`).
- Older versions of the LSP package keep custom servers in `LSP.sublime-settings` instead, under a `"clients"` key with
  the same object inside. **Preferences: LSP Settings** opens that file.

### Only for one project

In the `.sublime-project` file, under `settings` → `LSP`; the object is merged with the global one:

```json
{
  "folders": [{ "path": "." }],
  "settings": {
    "LSP": {
      "asyncapi": {
        "enabled": true,
        "command": ["java", "-jar", "/absolute/path/to/asyncapi-lsp-server-<version>.jar"],
        "selector": "source.json | source.yaml"
      }
    }
  }
}
```

To keep it off globally and on per project, set `"enabled": false` in the global entry and `"enabled": true` in the
project.

## Verify

Open an AsyncAPI file (see [VS Code → Verify](vscode.md#verify) for one). The status bar shows `asyncapi`; hovering
`asyncapi` shows its documentation; a mistake shows a diagnostic.

## Troubleshooting

- **Logs**: command palette → **LSP: Toggle Log Panel** shows the messages exchanged with the server. View → Show
  Console shows start-up failures (for example `java` not found); enable `log_debug` in **Preferences: LSP Settings**
  for more.
- **LSP: Troubleshoot Server** → `asyncapi` collects the configuration and environment the server was started with.
- **`java` not found**: give its full path in `command`.
- **Debug output from the server**: add `"-Dasyncapi.lsp.log.level=debug"` before `-jar` in `command`.

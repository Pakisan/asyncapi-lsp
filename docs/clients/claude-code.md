# Claude Code

Claude Code gets code intelligence (diagnostics after edits, go to definition, references, hover) from language
servers that plugins declare. This repository is a plugin marketplace with one plugin, `asyncapi-lsp`, which declares
this server for `.json`, `.yaml` and `.yml` files.

## Prerequisites

- Claude Code with plugin support.
- Java 21 or newer (`java -version`); `JAVA_HOME` is used when set.
- macOS or Linux (or WSL): the plugin's launcher is a POSIX shell script. `curl` or `wget`, and `shasum` or
  `sha256sum`, for the first download.

## Install

In Claude Code (2.1.275 or later), in one step:

```text
/plugin install asyncapi-lsp --marketplace Pakisan/asyncapi-lsp
```

or in two, on any version with plugins:

```text
/plugin marketplace add Pakisan/asyncapi-lsp
/plugin install asyncapi-lsp@asyncapi-lsp
```

or from a shell:

```bash
claude plugin marketplace add Pakisan/asyncapi-lsp
claude plugin install asyncapi-lsp@asyncapi-lsp
```

Restart Claude Code (or run `/reload-plugins`) so the server is picked up.

On the server's first start, the launcher (`claude-plugin/scripts/asyncapi-lsp`) downloads the release the plugin version
names, `asyncapi-lsp-server-<version>.jar`, from the
[GitHub releases](https://github.com/Pakisan/asyncapi-lsp/releases), checks it against the release's
`checksums_sha256.txt`, and keeps it in the plugin's data directory (`~/.claude/plugins/data/…`). Later starts use the
kept jar.

## Configuration

The plugin's server entry (`claude-plugin/.lsp.json`):

```json
{
  "asyncapi": {
    "command": "${CLAUDE_PLUGIN_ROOT}/scripts/asyncapi-lsp",
    "extensionToLanguage": { ".json": "json", ".yaml": "yaml", ".yml": "yaml" },
    "env": { "ASYNCAPI_LSP_HOME": "${CLAUDE_PLUGIN_DATA}" },
    "startupTimeout": 120000
  }
}
```

The launcher reads these environment variables, which you can set in the environment Claude Code starts from:

| variable | effect |
|----------|--------|
| `ASYNCAPI_LSP_JAR` | run this jar instead of downloading one (your own build, or a jar you downloaded) |
| `ASYNCAPI_LSP_VM_ARGS` | JVM options, e.g. `-Xmx512m -Dasyncapi.lsp.log.level=debug` |
| `ASYNCAPI_LSP_DOWNLOAD_URL` | base URL to download the release from instead of GitHub (a mirror holding the same files) |
| `JAVA_HOME` | the Java to run; otherwise `java` on `PATH` |

### Manual configuration, without the marketplace

Any plugin can declare the server. To write your own, make a directory with
`.claude-plugin/plugin.json` (`{ "name": "asyncapi-local" }`) and a `.lsp.json` at its root that runs the jar directly:

```json
{
  "asyncapi": {
    "command": "java",
    "args": ["-jar", "/absolute/path/to/asyncapi-lsp-server.jar"],
    "extensionToLanguage": { ".json": "json", ".yaml": "yaml", ".yml": "yaml" },
    "settings": {
      "asyncapi": { "references": { "remote": { "allowedHosts": ["raw.githubusercontent.com"] } } }
    }
  }
}
```

and load it with `claude --plugin-dir <that directory>`. `settings` is sent to the server; its keys are those of the
[VS Code settings](vscode.md#settings) without the `asyncapi.` prefix.

### Other JSON and YAML servers

Claude Code gives each file extension to one server: if another enabled plugin also claims `.json` or `.yaml`, the one
registered first wins. Disable the other plugin, or this one, for projects where you need the other.

## Verify

1. `/plugin`: `asyncapi-lsp` is installed and the **Errors** tab shows nothing for it.
2. Ask Claude to edit an AsyncAPI file and introduce a mistake (for example rename `version` to `versio` under
   `info`): after the edit, it reports the server's diagnostic.

## Troubleshooting

- **`/plugin` → Errors** shows start-up failures; `claude --debug` logs `LSP server asyncapi failed to start` with the
  reason.
- **"Java 21+ was not found"**: install Java 21+ or set `JAVA_HOME`.
- **Download or checksum failure**: check access to `github.com`, or download the jar yourself
  ([verify it](../verifying-downloads.md)) and set `ASYNCAPI_LSP_JAR`.
- **Windows (not WSL)**: the launcher does not run there; use the manual configuration above.

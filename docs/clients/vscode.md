# Visual Studio Code

The extension `asyncapi.asyncapi-lsp` starts the server (`java -jar`) over stdio for JSON and YAML files. The server jar
is bundled, so all you need besides the extension is Java.

## Prerequisites

- VS Code 1.75 or newer.
- Java 21 or newer: `java -version`. The extension uses `asyncapi.java.home`, then `JAVA_HOME`, then `java` on `PATH`.

## Install

**From a release (always available).**

1. Download `asyncapi-lsp-<version>.vsix` from the
   [GitHub releases](https://github.com/Pakisan/asyncapi-lsp/releases) (optionally [verify it](../verifying-downloads.md)).
2. Install it:

   ```bash
   code --install-extension asyncapi-lsp-<version>.vsix
   ```

   or Extensions view → **…** (Views and More Actions) → **Install from VSIX…**.

**From the Visual Studio Marketplace**, once a version is published there: Extensions view (`Ctrl+Shift+X` /
`Cmd+Shift+X`), search for `asyncapi-lsp`, **Install**; or `code --install-extension asyncapi.asyncapi-lsp`.

**Your own build**: see [Development](../development.md#vs-code).

## Enable

Nothing to do: the extension activates when a JSON or YAML file is opened, or when the workspace contains a file with
`asyncapi` in its name. The server decides which files are AsyncAPI documents (`asyncapi: …`) or component files
(`x-asyncapi-…: …`); other JSON/YAML files get no diagnostics.

## Settings

Put them in user or workspace `settings.json`:

```json
{
  "asyncapi.java.home": "/path/to/jdk-21",
  "asyncapi.server.vmArgs": ["-Xmx512m"],
  "asyncapi.validate.delay": 500,
  "asyncapi.references.remote.allowedHosts": ["raw.githubusercontent.com"],
  "asyncapi.format.sortKeys": true
}
```

| setting | default | meaning |
|---------|---------|---------|
| `asyncapi.java.home` | `""` | JDK/JRE (21+) used to run the server. Defaults to `JAVA_HOME`, then `java` on `PATH`. |
| `asyncapi.server.path` | `""` | Path to `asyncapi-lsp-server.jar`. Defaults to the jar bundled with the extension. |
| `asyncapi.server.vmArgs` | `[]` | Extra JVM arguments, e.g. `-Xmx512m`. |
| `asyncapi.server.port` | `0` | Debugging: connect to a server started with `--port <n>` instead of launching one. |
| `asyncapi.trace.server` | `off` | `off`, `messages` or `verbose`: traces the protocol in the output channel. |
| `asyncapi.validate.enable` | `true` | Validate AsyncAPI documents and component files. |
| `asyncapi.validate.delay` | `250` | Milliseconds to wait after an edit before validating. |
| `asyncapi.references.remote.allowedHosts` | `[]` | Hosts remote `$ref`s may be fetched from. `*` allows every host. |
| `asyncapi.references.remote.deniedHosts` | `[]` | Hosts remote `$ref`s are never fetched from. |
| `asyncapi.inlayHints.referenceTargets` | `true` | Show what a `$ref` points to. |
| `asyncapi.inlayHints.serverVariables` | `true` | Show server variable defaults inside `host` and `pathname`. |
| `asyncapi.inlayHints.contentTypes` | `true` | Show the content type a message inherits from `defaultContentType`. |
| `asyncapi.codeLens.enable` | `true` | Show reference and operation counts above components. |
| `asyncapi.format.sortKeys` | `false` | Sort keys in specification order when formatting JSON. |
| `asyncapi.workspace.scan` | `true` | Index the workspace for references, rename and workspace symbols. |
| `asyncapi.workspace.maxFiles` | `5000` | Maximum number of files to index. |

## Verify

1. Create `asyncapi.yaml`:

   ```yaml
   asyncapi: 3.0.0
   info:
     title: Demo
     version: 1.0.0
   channels:
     userSignedUp:
       address: user/signedup
   ```

2. Hover `asyncapi`: the specification's description appears.
3. Change `version: 1.0.0` to `versio: 1.0.0`: a diagnostic about the missing `version` appears, with a quick fix.

## Troubleshooting

- **"AsyncAPI language server not found"**: `asyncapi.server.path` points to a missing file. Clear it to use the bundled jar.
- **Java not found / `UnsupportedClassVersionError`**: Java is missing or older than 21. Set `asyncapi.java.home`.
- **Logs**: View → Output → **AsyncAPI Language Server**. Set `asyncapi.trace.server` to `verbose` to see the
  messages, and add `-Dasyncapi.lsp.log.level=debug` to `asyncapi.server.vmArgs` for the server's own debug log.
- **Restart**: **Developer: Reload Window**.

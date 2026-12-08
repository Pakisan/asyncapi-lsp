# Cursor

Cursor is built on VS Code and runs VS Code extensions, so it uses the same extension as [VS Code](vscode.md), with the
same `asyncapi.*` settings. Cursor's extension catalogue comes from [Open VSX](https://open-vsx.org) rather than the
Visual Studio Marketplace.

## Prerequisites

- Java 21 or newer (`java -version`), or a JDK you point to with `asyncapi.java.home`.

## Install

**From a release (always available).**

1. Download `asyncapi-lsp-<version>.vsix` from the
   [GitHub releases](https://github.com/Pakisan/asyncapi-lsp/releases) (optionally [verify it](../verifying-downloads.md)).
2. Command palette (`Cmd+Shift+P` / `Ctrl+Shift+P`) → **Extensions: Install from VSIX…** → pick the file. From a
   terminal, if Cursor's shell command is installed:

   ```bash
   cursor --install-extension asyncapi-lsp-<version>.vsix
   ```

**From Open VSX**, once a version is published there: Extensions panel (`Cmd+Shift+X` / `Ctrl+Shift+X`), search for
`asyncapi-lsp`, check that the publisher is `asyncapi`, **Install**.

## Configure

Cursor Settings → open the VS Code settings (`settings.json`) and add any `asyncapi.*` setting from the
[VS Code page](vscode.md#settings), for example:

```json
{
  "asyncapi.java.home": "/path/to/jdk-21",
  "asyncapi.references.remote.allowedHosts": ["raw.githubusercontent.com"]
}
```

## Verify

Open an AsyncAPI file as in [VS Code → Verify](vscode.md#verify): hover shows documentation, a broken document shows
diagnostics.

## Troubleshooting

Same as [VS Code](vscode.md#troubleshooting): Output panel → **AsyncAPI Language Server** for logs,
`asyncapi.java.home` if Java is not found. If the panel's search does not find the extension, install the VSIX.

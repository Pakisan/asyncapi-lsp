# Qoder

Qoder (the IDE) is a VS Code-based editor, so the [VS Code extension](vscode.md) and its `asyncapi.*` settings are what
connect it to the server.

> Qoder's own documentation covers its plugin marketplace (skills, MCP servers, agents) but, at the time of writing, not
> installing VS Code extensions. The steps below are the VS Code ones, which VS Code-based editors share. If a step
> differs in your Qoder version, please open an issue.

## Prerequisites

- Java 21 or newer (`java -version`), or a JDK you point to with `asyncapi.java.home`.

## Install

1. Download `asyncapi-lsp-<version>.vsix` from the
   [GitHub releases](https://github.com/Pakisan/asyncapi-lsp/releases) (optionally [verify it](../verifying-downloads.md)).
2. Command palette (`Cmd+Shift+P` / `Ctrl+Shift+P`) → **Extensions: Install from VSIX…** → pick the file. Or drag
   the `.vsix` onto the Extensions view.
3. Reload the window if asked.

If Qoder's Extensions view lists extensions from Open VSX, you can instead search there for `asyncapi-lsp` (publisher
`asyncapi`) once it is published.

## Configure

Open the user `settings.json` (command palette → **Preferences: Open User Settings (JSON)**) and add any setting from
the [VS Code page](vscode.md#settings):

```json
{
  "asyncapi.java.home": "/path/to/jdk-21",
  "asyncapi.validate.delay": 500
}
```

## Verify

Open an AsyncAPI file as in [VS Code → Verify](vscode.md#verify).

## Troubleshooting

Same as [VS Code](vscode.md#troubleshooting): Output panel → **AsyncAPI Language Server** for logs,
`asyncapi.java.home` if Java is not found.

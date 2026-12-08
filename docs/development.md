# Development: running your build in an editor

Build the server first ([Building](building.md)):

```bash
cd server && ./gradlew shadowJar   # server/build/libs/asyncapi-lsp-server.jar
```

Any client can then run that jar; the pages under [clients](clients) show how. This page covers the two editors whose
extensions live in this repository.

## VS Code

### Extension Development Host (F5)

1. Open `vscode-extension/` as the workspace folder in VS Code.
2. `npm install`, then `npm run copy-server` to copy the jar into `vscode-extension/server/`.
3. Press **F5** (or run **Debug: Start Debugging**) and pick **Launch Client**. VS Code compiles the client (`npm run
   watch`) and opens a second window, the *Extension Development Host*, with the extension loaded.
4. Open an AsyncAPI file there. The **AsyncAPI Language Server** output channel shows the server's log.
5. After changing the client, run **Developer: Reload Window** in the host window. After rebuilding the server, run
   `npm run copy-server` again and reload.

To use a jar elsewhere without copying, set `asyncapi.server.path` in the host window's settings. To debug the server
itself, start it with `--port 5007` under your JVM debugger and set `asyncapi.server.port` to `5007`.

### Install a local build

```bash
cd vscode-extension
npx @vscode/vsce package
code --install-extension asyncapi-lsp-<version>.vsix
```

Or in VS Code: Extensions view → **…** (Views and More Actions) → **Install from VSIX…**.

## Zed

Zed builds extensions itself and needs Rust from [rustup](https://rustup.rs).

1. Command palette → **zed: install dev extension** (or the **Install Dev Extension** button on the Extensions page),
   and select the `zed-extension/` directory. An installed published version is replaced by the dev extension.
2. Point it at your jar instead of a downloaded release, in Zed's `settings.json`:

   ```json
   {
     "lsp": {
       "asyncapi-language-server": {
         "binary": {
           "path": "java",
           "arguments": ["-jar", "<path-to>/asyncapi-lsp/server/build/libs/asyncapi-lsp-server.jar"]
         }
       }
     }
   }
   ```

   `path` may also be an absolute path to a JDK's `bin/java`.
3. After rebuilding the jar, run **editor: restart language server** (or reopen the file).
4. Logs: **zed: open log**. For more output, quit Zed and start it from a terminal with `zed --foreground`.

Without a `binary.path` the extension downloads the latest release jar from GitHub (see [Zed](clients/zed.md)).

## Claude Code

Load the in-repo plugin for one session, without installing it:

```bash
ASYNCAPI_LSP_JAR="$PWD/server/build/libs/asyncapi-lsp-server.jar" claude --plugin-dir ./claude-plugin
```

`ASYNCAPI_LSP_JAR` makes the plugin's launcher use your build instead of downloading a release. See
[Claude Code](clients/claude-code.md).

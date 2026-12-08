# Building

The repository has three parts:

| directory | what it builds | toolchain |
|-----------|----------------|-----------|
| `server/` | the language server, `asyncapi-lsp-server.jar` (a self-contained "fat" jar) | JDK 21 (Gradle wrapper included) |
| `vscode-extension/` | the VS Code extension, `asyncapi-lsp-<version>.vsix`, with the jar bundled | Node.js 20+ |
| `zed-extension/` | the Zed extension (WebAssembly) | Rust via [rustup](https://rustup.rs), target `wasm32-wasip2` |

Editors only need a Java 21+ runtime to *run* the server; the toolchains above are for building it.

## Prerequisites

```bash
java -version     # 21 or newer
node --version    # 20 or newer
rustup target add wasm32-wasip2
```

## Server

The Gradle wrapper lives in `server/`:

```bash
cd server
./gradlew build shadowJar
```

- `build` compiles and runs the tests.
- `shadowJar` writes `server/build/libs/asyncapi-lsp-server.jar`.
- `-Pasyncapi.lsp.version=1.2.3` builds another version (the default is the one in `server/build.gradle.kts`).

Check the jar:

```bash
java -jar build/libs/asyncapi-lsp-server.jar --version
```

### Running it

```bash
java -jar server/build/libs/asyncapi-lsp-server.jar              # stdio: what editors use
java -jar server/build/libs/asyncapi-lsp-server.jar --port 5007  # TCP on localhost:5007, for debugging
```

stdout carries the protocol; logs go to stderr. Set the log level with a system property:

```bash
java -Dasyncapi.lsp.log.level=debug -jar server/build/libs/asyncapi-lsp-server.jar
```

### Debugging the server

1. Start it in TCP mode from your IDE (main class `com.asyncapi.lsp.MainKt`, program arguments `--port 5007`) with the
   debugger attached.
2. Point a client at the port instead of letting it start its own server. In VS Code set
   `"asyncapi.server.port": 5007` (see [VS Code](clients/vscode.md)).

### Tests against the TCK and the specification examples

The test suite also runs the [AsyncAPI TCK](https://github.com/asyncapi/tck) and the
[specification](https://github.com/asyncapi/spec)'s examples when you point it at local checkouts:

```bash
./gradlew test -Dasyncapi.tck=<path-to>/tck -Dasyncapi.spec=<path-to>/spec
```

### Refreshing the bundled JSON Schemas

The schemas come from [spec-json-schemas](https://github.com/asyncapi/spec-json-schemas) (`draft-07`) and are bundled in
the jar. To update them from a local checkout:

```bash
./gradlew syncSchemas -PspecJsonSchemas=<path-to>/spec-json-schemas
```

The source commit is recorded in `server/src/main/resources/schemas/SOURCE`.

## VS Code extension

```bash
cd vscode-extension
npm install            # also installs client/
npm run copy-server    # copies ../server/build/libs/asyncapi-lsp-server.jar into server/
npm run compile        # tsc -b
npx @vscode/vsce package
```

`vsce package` runs `copy-server` and `compile` itself (`vscode:prepublish`), so the server jar must be built first. It
writes `asyncapi-lsp-<version>.vsix`.

## Zed extension

```bash
cd zed-extension
cargo build --target wasm32-wasip2 --release
```

Zed compiles the extension itself when you install it as a dev extension (see [Development](development.md)); this
command is a quick check that it builds.

## Release artifacts

`./gradlew releaseArtifacts` (in `server/`) collects what a release publishes into `server/build/release/`:
`asyncapi-lsp-server-<version>.jar` and, if it has been packaged, the VSIX. See [Releasing](releasing.md).

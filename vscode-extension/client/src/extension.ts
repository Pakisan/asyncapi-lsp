import * as fs from 'fs';
import * as net from 'net';
import * as path from 'path';
import * as vscode from 'vscode';
import {
    Executable,
    LanguageClient,
    LanguageClientOptions,
    Location as LspLocation,
    Position as LspPosition,
    ServerOptions,
    StreamInfo,
} from 'vscode-languageclient/node';

let client: LanguageClient | undefined;

/** Virtual documents the server serves: remote `$ref` targets and the bundled JSON Schemas. */
const VIRTUAL_SCHEMES = ['asyncapi-remote', 'asyncapi-schema'];

export async function activate(context: vscode.ExtensionContext): Promise<void> {
    const config = vscode.workspace.getConfiguration('asyncapi');

    const clientOptions: LanguageClientOptions = {
        documentSelector: [
            { scheme: 'file', language: 'json' },
            { scheme: 'file', language: 'yaml' },
            { scheme: 'untitled', language: 'json' },
            { scheme: 'untitled', language: 'yaml' },
        ],
        initializationOptions: { asyncapi: config },
        synchronize: { configurationSection: 'asyncapi' },
        outputChannelName: 'AsyncAPI Language Server',
    };

    client = new LanguageClient('asyncapi', 'AsyncAPI Language Server', serverOptions(context, config), clientOptions);

    // Code lenses carry `[uri, position, locations]` in LSP shape; VS Code wants its own types.
    context.subscriptions.push(vscode.commands.registerCommand(
        'asyncapi.showReferences',
        (uri: string, position: LspPosition, locations: LspLocation[]) => {
            const converter = client!.protocol2CodeConverter;
            return vscode.commands.executeCommand(
                'editor.action.showReferences',
                vscode.Uri.parse(uri),
                converter.asPosition(position),
                locations.map(location => converter.asLocation(location)),
            );
        },
    ));

    // Read-only views of remote documents and bundled schemas, fetched from the server.
    const provider: vscode.TextDocumentContentProvider = {
        provideTextDocumentContent: async (uri: vscode.Uri) => {
            const result = await client!.sendRequest<{ text: string }>('asyncapi/remoteContent', { uri: uri.toString() });
            return result?.text ?? '';
        },
    };
    for (const scheme of VIRTUAL_SCHEMES) {
        context.subscriptions.push(vscode.workspace.registerTextDocumentContentProvider(scheme, provider));
    }

    await client.start();
}

export function deactivate(): Thenable<void> | undefined {
    return client?.stop();
}

function serverOptions(context: vscode.ExtensionContext, config: vscode.WorkspaceConfiguration): ServerOptions {
    // Debugging: attach to a server already listening (`java -jar … --port 5007`).
    const port = config.get<number>('server.port', 0);
    if (port > 0) {
        return () => new Promise<StreamInfo>((resolve, reject) => {
            const socket = net.connect({ port, host: '127.0.0.1' }, () => resolve({ reader: socket, writer: socket }));
            socket.on('error', reject);
        });
    }

    const jar = config.get<string>('server.path') || context.asAbsolutePath(path.join('server', 'asyncapi-lsp-server.jar'));
    if (!fs.existsSync(jar)) {
        vscode.window.showErrorMessage(
            `AsyncAPI language server not found at ${jar}. Build it with './gradlew shadowJar' or set 'asyncapi.server.path'.`,
        );
    }
    const executable: Executable = {
        command: javaExecutable(config),
        args: [...config.get<string[]>('server.vmArgs', []), '-jar', jar],
    };
    return { run: executable, debug: executable };
}

function javaExecutable(config: vscode.WorkspaceConfiguration): string {
    const binary = process.platform === 'win32' ? 'java.exe' : 'java';
    const home = config.get<string>('java.home') || process.env.JAVA_HOME;
    return home ? path.join(home, 'bin', binary) : binary;
}

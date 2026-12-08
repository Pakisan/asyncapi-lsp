package com.asyncapi.lsp

import org.apache.logging.log4j.LogManager
import org.eclipse.lsp4j.launch.LSPLauncher
import java.io.InputStream
import java.io.OutputStream
import java.io.PrintStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors

private val log = LogManager.getLogger("com.asyncapi.lsp.Main")

/**
 * Starts the server.
 *
 * - no arguments / `--stdio`: speak LSP over stdin/stdout (what editors use);
 * - `--port <n>`: listen on localhost:n and serve every connection (handy for debugging from an IDE);
 * - `--version`: print the version and exit.
 */
fun main(args: Array<String>) {
    if ("--version" in args) {
        println("asyncapi-lsp-server " + (AsyncAPILanguageServer::class.java.`package`?.implementationVersion ?: "development build"))
        return
    }
    val port = args.indexOf("--port").takeIf { it >= 0 }?.let { args.getOrNull(it + 1)?.toIntOrNull() }
    if (port != null) tcp(port) else stdio()
}

private fun stdio() {
    // stdout belongs to the protocol: anything else printed there corrupts the stream.
    val protocolOut: OutputStream = System.out
    System.setOut(PrintStream(System.err, true))
    serve(System.`in`, protocolOut, exitOnExit = true)
}

private fun tcp(port: Int) {
    val pool = Executors.newCachedThreadPool()
    ServerSocket(port, 50, InetAddress.getLoopbackAddress()).use { socket ->
        log.info("AsyncAPI language server listening on localhost:{}", port)
        while (true) {
            val connection = socket.accept()
            pool.submit {
                connection.use { serve(it.getInputStream(), it.getOutputStream(), exitOnExit = false) }
            }
        }
    }
}

private fun serve(input: InputStream, output: OutputStream, exitOnExit: Boolean) {
    val server = AsyncAPILanguageServer(exitOnExit)
    val launcher = LSPLauncher.createServerLauncher(server, input, output)
    server.connect(launcher.remoteProxy)
    log.info("AsyncAPI language server started")
    launcher.startListening().get()
}

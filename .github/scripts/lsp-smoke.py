#!/usr/bin/env python3
"""Starts the server jar over stdio as an editor would: initialize, open a document, shutdown, exit.

Usage: python3 .github/scripts/lsp-smoke.py path/to/asyncapi-lsp-server.jar
Fails when the server does not answer, answers without capabilities, or does not exit cleanly.
"""
import json
import subprocess
import sys
import threading

jar = sys.argv[1]
server = subprocess.Popen(["java", "-jar", jar], stdin=subprocess.PIPE, stdout=subprocess.PIPE)
timer = threading.Timer(60, server.kill)
timer.start()


def send(message):
    body = json.dumps({"jsonrpc": "2.0", **message}).encode()
    server.stdin.write(b"Content-Length: %d\r\n\r\n" % len(body) + body)
    server.stdin.flush()


def receive():
    length = None
    while True:
        line = server.stdout.readline()
        if not line:
            sys.exit("the server closed stdout before answering")
        line = line.strip()
        if not line:
            break
        name, _, value = line.decode().partition(":")
        if name.lower() == "content-length":
            length = int(value)
    return json.loads(server.stdout.read(length))


def answer(request_id):
    while True:
        message = receive()
        if message.get("id") == request_id and "method" not in message:
            return message
        if "method" in message and "id" in message:  # a request from the server: answer it empty
            send({"id": message["id"], "result": None})


send({"id": 1, "method": "initialize", "params": {"processId": None, "rootUri": None, "capabilities": {}}})
capabilities = answer(1).get("result", {}).get("capabilities")
if not capabilities or "hoverProvider" not in capabilities:
    sys.exit(f"initialize returned no usable capabilities: {capabilities}")
send({"method": "initialized", "params": {}})
send({"method": "textDocument/didOpen", "params": {"textDocument": {
    "uri": "file:///smoke/asyncapi.yaml", "languageId": "yaml", "version": 1,
    "text": "asyncapi: 3.0.0\ninfo:\n  title: Smoke\n  version: 1.0.0\n"}}})
send({"id": 2, "method": "shutdown"})
answer(2)
send({"method": "exit"})
code = server.wait()
timer.cancel()
if code != 0:
    sys.exit(f"the server exited with {code}")
print(f"OK: {len(capabilities)} capabilities, clean exit")

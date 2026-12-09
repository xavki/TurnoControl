"""Constant-time answer for POST /auth/v1/recover (TurnoControl 0.4.0, docs/ARQUITECTURA_0.4.0.md §4.2).

GoTrue sends the e-mail inside the request, so its answer takes longer when the account exists (measured: 40-50 ms
against 12-16 ms with a local SMTP; more with a real provider). This guard answers every request with the same
`200 {}` after the same fixed delay, and hands the request to GoTrue in the background: the response time no longer
depends on whether the account exists, nor on the SMTP provider.

Standard library only. Internal network only (the gateway proxies to it). No body is logged.
"""
import http.client
import json
import os
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

UPSTREAM_HOST = os.environ.get("TURNO_GUARD_UPSTREAM_HOST", "turnocontrol-auth")
UPSTREAM_PORT = int(os.environ.get("TURNO_GUARD_UPSTREAM_PORT", "9999"))
FLOOR_SECONDS = int(os.environ.get("TURNO_RECOVER_FLOOR_MS", "1500")) / 1000
MAX_BODY = 4096
# Bounded background work: beyond this, requests still get the same answer at the same time but are not forwarded
# (GoTrue's own per-IP limit would refuse them anyway).
SLOTS = threading.BoundedSemaphore(int(os.environ.get("TURNO_GUARD_CONCURRENCY", "8")))
ANSWER = b"{}"


def forward(body: bytes, client_ip: str) -> None:
    try:
        connection = http.client.HTTPConnection(UPSTREAM_HOST, UPSTREAM_PORT, timeout=30)
        connection.request("POST", "/recover", body, {"Content-Type": "application/json", "X-Turno-Client-Ip": client_ip})
        connection.getresponse().read()
        connection.close()
    except OSError:
        pass  # The client already got its answer; failures are visible in GoTrue's log, never to the client.
    finally:
        SLOTS.release()


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "turno-recover-guard"
    sys_version = ""

    def log_message(self, *args):  # Privacy: nothing about requests is logged.
        return

    def _answer(self, started: float) -> None:
        time.sleep(max(0.0, FLOOR_SECONDS - (time.monotonic() - started)))
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(ANSWER)))
        self.end_headers()
        self.wfile.write(ANSWER)

    def do_POST(self):
        started = time.monotonic()
        length = int(self.headers.get("Content-Length") or 0)
        body = self.rfile.read(min(length, MAX_BODY)) if 0 < length <= MAX_BODY else b""
        if self.path == "/recover" and body:
            try:
                json.loads(body)
                valid = True
            except ValueError:
                valid = False
            if valid and SLOTS.acquire(blocking=False):
                threading.Thread(target=forward, args=(body, self.headers.get("X-Turno-Client-Ip", "")), daemon=True).start()
        self._answer(started)

    def do_GET(self):
        if self.path == "/healthz":
            self.send_response(200)
            self.send_header("Content-Length", "2")
            self.end_headers()
            self.wfile.write(b"ok")
        else:
            self.send_response(404)
            self.send_header("Content-Length", "0")
            self.end_headers()


if __name__ == "__main__":
    ThreadingHTTPServer(("0.0.0.0", 8080), Handler).serve_forever()

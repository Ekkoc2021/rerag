"""Bounded internal RPC for the synthetic operator workspace. No request bodies in logs."""
import hmac
import json
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path


class BoundedServer(ThreadingHTTPServer):
    slots = threading.BoundedSemaphore(4)

    def process_request(self, request, address):
        if not self.slots.acquire(False):
            self.shutdown_request(request)
            return
        request.settimeout(5)
        try:
            super().process_request(request, address)
        except Exception:
            self.slots.release()
            raise

    def process_request_thread(self, request, address):
        try:
            super().process_request_thread(request, address)
        finally:
            self.slots.release()


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def reply(self, code, value=None):
        payload = json.dumps(value, allow_nan=False, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def do_POST(self):
        if not hmac.compare_digest(self.headers.get("Authorization", "").encode(), self.server.authorization):
            return self.reply(401)
        if self.path not in self.server.routes:
            return self.reply(404)
        try:
            size = int(self.headers.get("Content-Length", "0"))
            if not 0 < size <= 65536:
                return self.reply(413)
            self.reply(200, self.server.routes[self.path](json.loads(self.rfile.read(size))))
        except (KeyError, ValueError, TypeError):
            self.reply(422)
        except (ConnectionError, TimeoutError):
            return
        except Exception:
            self.reply(503)


def serve(key_file, routes):
    key = Path(key_file).read_text().strip()
    if len(key) != 64:
        raise ValueError("invalid credential")
    with BoundedServer(("0.0.0.0", 8085), Handler) as server:
        server.authorization = ("Bearer " + key).encode()
        server.routes = routes
        server.serve_forever()

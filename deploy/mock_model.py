"""OpenAI-compatible fixture for local end-to-end checks."""
import os
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


class Model(BaseHTTPRequestHandler):
    def do_POST(self):
        request = self.rfile.read(int(self.headers["Content-Length"]))
        if b"fixture-timeout" in request:
            time.sleep(3)
            return
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()
        self.wfile.write(b'data: {"choices":[{"delta":{"content":"Fixture reply"}}]}\n\ndata: [DONE]\n\n')


if __name__ == "__main__":
    ThreadingHTTPServer((os.environ.get("MOCK_MODEL_HOST", "127.0.0.1"), 38012), Model).serve_forever()

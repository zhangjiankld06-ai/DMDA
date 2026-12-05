# -*- coding: utf-8 -*-
"""
开发服务器（静态页面 + API 反向代理）
角色等价于前端工程里的 Vite dev server + proxy：
  - GET /            返回 frontend-standalone/index.html
  - GET /api/...     转发到后端 http://127.0.0.1:8080（避免浏览器跨域）
用法：python web_server.py  然后浏览器访问 http://localhost:5173
"""
import os
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

BACKEND = "http://127.0.0.1:8080"
FRONTEND_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "frontend-standalone")


class DevServer(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def do_GET(self):
        if self.path.startswith("/api/"):
            self.proxy(self.path)
        elif self.path in ("/", "/index.html"):
            with open(os.path.join(FRONTEND_DIR, "index.html"), "rb") as f:
                body = f.read()
            self._send(200, "text/html; charset=utf-8", body)
        else:
            self._send(404, "text/plain; charset=utf-8", b"404")

    def proxy(self, path):
        # 中文等非 ASCII 字符按 URL 规则转义后再转发
        safe_path = urllib.parse.quote(path, safe="/%?=&+")
        try:
            with urllib.request.urlopen(BACKEND + safe_path, timeout=60) as r:
                body = r.read()
                self._send(r.status, "application/json; charset=utf-8", body)
        except urllib.error.HTTPError as e:
            self._send(e.code, "application/json; charset=utf-8", e.read())
        except Exception as e:
            self._send(502, "text/plain; charset=utf-8", str(e).encode())

    def _send(self, code, ctype, body):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, fmt, *args):
        print("[dev]", fmt % args, flush=True)


if __name__ == "__main__":
    print(f"开发服务器启动: http://localhost:5173  (API 代理 -> {BACKEND})", flush=True)
    ThreadingHTTPServer(("127.0.0.1", 5173), DevServer).serve_forever()

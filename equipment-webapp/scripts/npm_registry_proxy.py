# -*- coding: utf-8 -*-
"""
npm registry 本地代理（解决沙箱外 npm 无 DNS 的问题）
原理：python(沙箱内网络快) 监听 4873，把 npm 的元数据/tarball 请求转发到 npmmirror，
      npm(沙箱外) 只需连 127.0.0.1 —— localhost 连接不需要 DNS。
用法：python npm_registry_proxy.py   然后前端执行：
      npm install --registry=http://127.0.0.1:4873 --legacy-peer-deps
"""
import os
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

UPSTREAM = "https://registry.npmmirror.com"
CACHE_DIR = os.path.join(os.environ.get("TEMP", "/tmp"), "npm_proxy_cache")

MIME = {".json": "application/json", ".tgz": "application/octet-stream"}


class Proxy(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def do_GET(self):
        key = self.path.replace("/", "_").replace("?", "_q_")
        cache_path = os.path.join(CACHE_DIR, key)
        # 磁盘缓存命中则直接回
        if os.path.isfile(cache_path):
            with open(cache_path, "rb") as f:
                body = f.read()
            return self._send(body, cache_path)
        # 未命中 → 转发上游
        try:
            req = urllib.request.Request(UPSTREAM + self.path,
                                         headers={"Accept": self.headers.get("Accept", "*/*"),
                                                  "User-Agent": self.headers.get("User-Agent", "npm")})
            with urllib.request.urlopen(req, timeout=120) as r:
                body = r.read()
        except urllib.error.HTTPError as e:
            self.send_response(e.code)
            self.end_headers()
            self.wfile.write(e.read() if e.fp else b"")
            return
        except Exception as e:
            self.send_response(502)
            self.end_headers()
            self.wfile.write(str(e).encode())
            return
        os.makedirs(CACHE_DIR, exist_ok=True)
        with open(cache_path, "wb") as f:  # 写缓存
            f.write(body)
        self._send(body, cache_path)

    def _send(self, body, cache_path):
        ext = ".tgz" if self.path.endswith(".tgz") else ".json"
        self.send_response(200)
        self.send_header("Content-Type", MIME[ext])
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, fmt, *args):
        print("[proxy]", fmt % args, flush=True)


if __name__ == "__main__":
    os.makedirs(CACHE_DIR, exist_ok=True)
    print(f"npm registry 代理启动: http://127.0.0.1:4873 -> {UPSTREAM}", flush=True)
    ThreadingHTTPServer(("127.0.0.1", 4873), Proxy).serve_forever()

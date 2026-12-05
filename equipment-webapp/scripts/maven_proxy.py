# -*- coding: utf-8 -*-
"""
本地 Maven 下载代理
背景：本机防火墙拦截 java.exe 的出站连接，但 Python/curl 网络正常。
原理：Maven 把仓库镜像指向本代理 => 代理收到请求后用 Python 去官方仓库下载并转发。
缓存：所有文件落盘到 D:/maven-proxy-cache，重复请求秒回。

用法：
    python maven_proxy.py            # 启动代理（监听 127.0.0.1:8888）
    然后用 backend/maven-settings-proxy.xml 跑 mvn
"""
import os
import urllib.request
import urllib.error
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Thread

PORT = 8888
UPSTREAMS = [
    "https://repo.maven.apache.org/maven2",   # Maven 官方中央仓库
    "https://maven.aliyun.com/repository/public",  # 阿里云镜像（备用）
]
CACHE_DIR = r"D:/maven-proxy-cache"


class ProxyHandler(BaseHTTPRequestHandler):
    def do_GET(self):
        # 请求路径形如 /maven/<group>/<artifact>/<version>/<file>
        path = self.path.split("?")[0]
        if not path.startswith("/maven/"):
            self.send_error(404, "only /maven/* is served")
            return
        rel = path[len("/maven/"):]
        cache_file = os.path.join(CACHE_DIR, *rel.split("/"))

        # 1) 命中磁盘缓存
        if os.path.isfile(cache_file):
            self._serve_file(cache_file)
            return

        # 2) 逐个上游尝试下载
        data = None
        for up in UPSTREAMS:
            url = f"{up}/{rel}"
            try:
                with urllib.request.urlopen(url, timeout=30) as r:
                    data = r.read()
                break
            except urllib.error.HTTPError as e:
                if e.code == 404:
                    continue  # 换下一个上游
                raise
            except Exception:
                continue

        if data is None:
            self.send_error(404, f"not found upstream: {rel}")
            return

        # 3) 写入缓存并回传
        os.makedirs(os.path.dirname(cache_file), exist_ok=True)
        with open(cache_file, "wb") as f:
            f.write(data)
        self._serve_bytes(data)
        print(f"[proxy] downloaded {rel} ({len(data)//1024} KB)", flush=True)

    def _serve_file(self, fp):
        with open(fp, "rb") as f:
            self._serve_bytes(f.read())

    def _serve_bytes(self, data):
        self.send_response(200)
        self.send_header("Content-Type", "application/octet-stream")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, *args):  # 静默访问日志，仅保留下载日志
        pass


def main():
    os.makedirs(CACHE_DIR, exist_ok=True)
    server = ThreadingHTTPServer(("127.0.0.1", PORT), ProxyHandler)
    print(f"Maven 代理已启动: http://127.0.0.1:{PORT}/maven  (缓存目录 {CACHE_DIR})", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()

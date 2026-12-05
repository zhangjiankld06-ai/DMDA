# -*- coding: utf-8 -*-
"""
启动后端 + 前端（完全脱离父进程，会话结束也不会被回收）
用法：python scripts/start_all.py
停止：python scripts/start_all.py stop
"""
import os
import subprocess
import sys
import time

BASE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BACKEND = os.path.join(BASE, "backend")
FRONTEND = os.path.join(BASE, "frontend")
LOGS = os.path.join(BASE, "logs")
JAVA = r"C:\Program Files\Java\jdk-24\bin\java.exe"
MAVEN = r"D:\apache-maven-3.9.11"
NODE = r"C:\Users\zj\.kunlunxiaozhi\binaries\node\versions\22.22.2-3\node.exe"

DETACHED = 0x00000008 | 0x00000200  # DETACHED_PROCESS | CREATE_NEW_PROCESS_GROUP


def clean_env():
    env = os.environ.copy()
    for k in ["http_proxy", "https_proxy", "HTTP_PROXY", "HTTPS_PROXY",
              "SERVER__PORT", "SERVER__HOST", "ELECTRON_RUN_AS_NODE"]:
        env.pop(k, None)
    env["NODE_OPTIONS"] = "--dns-result-order=ipv4first"
    return env


def start_backend():
    os.makedirs(LOGS, exist_ok=True)
    out = open(os.path.join(LOGS, "backend.log"), "ab")
    err = open(os.path.join(LOGS, "backend.err"), "ab")
    args = [
        JAVA, "--enable-native-access=ALL-UNNAMED", "-Djava.net.preferIPv4Stack=true",
        "-classpath", os.path.join(MAVEN, "boot", "plexus-classworlds-2.9.0.jar"),
        "-Dclassworlds.conf=" + os.path.join(MAVEN, "bin", "m2.conf"),
        "-Dmaven.home=" + MAVEN,
        "-Dlibrary.jansi.path=" + os.path.join(MAVEN, "lib"),
        "-Dmaven.multiModuleProjectDirectory=" + BACKEND,
        "org.codehaus.plexus.classworlds.launcher.Launcher",
        "-s", "maven-settings.xml", "spring-boot:run",
    ]
    p = subprocess.Popen(args, cwd=BACKEND, env=clean_env(),
                         stdout=out, stderr=err, stdin=subprocess.DEVNULL,
                         creationflags=DETACHED, close_fds=True)
    print("backend pid =", p.pid)


def start_frontend():
    os.makedirs(LOGS, exist_ok=True)
    out = open(os.path.join(LOGS, "frontend.log"), "ab")
    err = open(os.path.join(LOGS, "frontend.err"), "ab")
    args = [NODE, "node_modules/vite/bin/vite.js", "--port", "5173"]
    p = subprocess.Popen(args, cwd=FRONTEND, env=clean_env(),
                         stdout=out, stderr=err, stdin=subprocess.DEVNULL,
                         creationflags=DETACHED, close_fds=True)
    print("frontend pid =", p.pid)


def stop_all():
    subprocess.run(["taskkill", "/F", "/IM", "java.exe"], capture_output=True)
    # 只杀监听 5173 的 node
    r = subprocess.run(["netstat", "-ano"], capture_output=True, text=True,
                       encoding="gbk", errors="ignore")
    pids = set()
    for line in r.stdout.splitlines():
        if ":5173" in line and "LISTENING" in line:
            pids.add(line.split()[-1])
    for pid in pids:
        subprocess.run(["taskkill", "/F", "/PID", pid], capture_output=True)
        print("stopped node", pid)
    print("done")


if __name__ == "__main__":
    if len(sys.argv) > 1 and sys.argv[1] == "stop":
        stop_all()
    else:
        start_backend()
        time.sleep(2)
        start_frontend()
        print("started; 等待约 40 秒后访问 http://localhost:5173")

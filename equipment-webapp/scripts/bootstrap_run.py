# -*- coding: utf-8 -*-
"""
spring-boot:run 启动引导器（沙箱环境专用）
循环：跑 mvn spring-boot:run（45秒超时）——超时=启动成功；退出=有缺失构件，下载后重试。
用法：python bootstrap_run.py
"""
import os
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import fetch_deps as fd

MVN_CMD = [fd.GIT_BASH, fd.MVN_SH, "-o", "-s", fd.SETTINGS, "spring-boot:run"]


def main():
    for round_no in range(1, 20):
        print(f"--- 第 {round_no} 轮 spring-boot:run ---", flush=True)
        fd.clean_lastupdated()
        fd.write_remote_repos()
        try:
            r = subprocess.run(MVN_CMD, cwd=fd.BACKEND_DIR, capture_output=True,
                                text=True, encoding="utf-8", errors="replace", timeout=45)
        except subprocess.TimeoutExpired:
            print("45 秒未退出 = Spring Boot 启动成功（应用在运行）", flush=True)
            return 0
        missing = fd.parse_missing(r.stdout + "\n" + r.stderr)
        if not missing:
            print("无缺失构件但启动失败，输出尾部：", flush=True)
            print((r.stdout + r.stderr)[-2500:], flush=True)
            return 1
        print(f"缺 {len(missing)} 个构件：", flush=True)
        for g, a, v, p in sorted(missing):
            ok = fd.fetch_artifact(g, a, v, p)
            print(f"  {'OK' if ok else 'FAIL'} {g}:{a}:{v}:{p}", flush=True)
    return 2


if __name__ == "__main__":
    sys.exit(main())

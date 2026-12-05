# -*- coding: utf-8 -*-
"""诊断：从 Python 调用 OCR 脚本，查看返回码与原始输出"""
import subprocess
import sys
import os

HERE = os.path.dirname(os.path.abspath(__file__))
ps1 = os.path.join(HERE, "ocr_win.ps1")
img = sys.argv[1] if len(sys.argv) > 1 else r"C:\Users\zj\AppData\Local\Temp\ocr_test.png"

# 用 pwsh/powershell 全路径，避免 PATH 问题
cands = [
    r"C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe",
    "powershell",
]
for exe in cands:
    try:
        r = subprocess.run([exe, "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", ps1, "-Path", img],
                           capture_output=True, timeout=120)
        print("exe:", exe)
        print("returncode:", r.returncode)
        print("stdout bytes:", len(r.stdout))
        print("stdout utf8:", r.stdout.decode("utf-8", errors="ignore")[:400])
        print("stdout gbk:", r.stdout.decode("gbk", errors="ignore")[:400])
        print("stderr gbk:", r.stderr.decode("gbk", errors="ignore")[:600])
        break
    except Exception as e:
        print("failed:", exe, type(e).__name__, e)

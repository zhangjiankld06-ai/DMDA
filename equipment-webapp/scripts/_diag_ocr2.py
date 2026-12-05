# -*- coding: utf-8 -*-
"""诊断 2：完整路径 + 输出文件检查"""
import os
import subprocess
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
PS = r"C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe"
PS1 = os.path.join(HERE, "ocr_win.ps1")
IMG = r"C:\Users\zj\AppData\Local\Temp\ocr_test.png"
OUT = os.path.join(tempfile.gettempdir(), "_ocr_diag.txt")

print("ps exists:", os.path.exists(PS))
print("ps1 exists:", os.path.exists(PS1))
print("img exists:", os.path.exists(IMG))
if os.path.exists(OUT):
    os.remove(OUT)

r = subprocess.run([PS, "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", PS1,
                    "-Path", IMG, "-Out", OUT],
                   capture_output=True, timeout=180)
print("returncode:", r.returncode)
print("stdout:", r.stdout.decode("utf-8", errors="ignore")[:200])
print("stderr:", r.stderr.decode("gbk", errors="ignore")[:800])
print("out exists:", os.path.exists(OUT))
if os.path.exists(OUT):
    with open(OUT, encoding="utf-8-sig", errors="ignore") as f:
        print("content:", f.read()[:400])

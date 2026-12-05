# -*- coding: utf-8 -*-
"""诊断 3：直接调用 extract_text.ocr_image，逐步打印"""
import os
import subprocess
import sys
import tempfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import extract_text as et

IMG = r"C:\Users\zj\AppData\Local\Temp\ocr_test.png"
OUT = os.path.join(tempfile.gettempdir(), "_ocr_dbg.txt")

print("PS_EXE:", et.PS_EXE, os.path.exists(et.PS_EXE))
print("PS1:", et.OCR_PS1, os.path.exists(et.OCR_PS1))
if os.path.exists(OUT):
    os.remove(OUT)

exe = et.PS_EXE if os.path.exists(et.PS_EXE) else "powershell"
print("using:", exe)
r = subprocess.run([exe, "-NoProfile", "-ExecutionPolicy", "Bypass",
                    "-File", et.OCR_PS1, "-Path", IMG, "-Out", OUT],
                   capture_output=True, timeout=180)
print("rc:", r.returncode)
print("stderr:", r.stderr.decode("gbk", errors="ignore")[:500])
print("out exists:", os.path.exists(OUT))
if os.path.exists(OUT):
    with open(OUT, encoding="utf-8-sig", errors="ignore") as f:
        content = f.read()
    print("raw content:", repr(content[:200]))
    lines = [et.clean_text(l) for l in content.splitlines() if l.strip()]
    print("cleaned lines:", lines)

print("=== ocr_image() 返回 ===")
print(et.ocr_image(IMG))

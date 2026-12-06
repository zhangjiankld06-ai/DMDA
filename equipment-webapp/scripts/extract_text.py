# -*- coding: utf-8 -*-
"""
统一文本提取：图片 / PDF → 纯文本
- 图片：调用 Windows 内置 OCR（ocr_win.ps1，免安装）
- PDF：优先抽文字层（PyMuPDF）；无文字层（扫描件）则渲染页面后 OCR
用法：python scripts/extract_text.py <文件路径> [--max-pages 3]
输出：JSON 到 stdout  {"ok":true,"kind":"pdf","text":"...","engine":"pymupdf|ocr","pages":N}
"""
import json
import os
import re
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
OCR_PS1 = os.path.join(HERE, "ocr_win.ps1")
PS_EXE = r"C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe"

CJK = r"\u4E00-\u9FFF"


def clean_text(text):
    """OCR 后处理：去汉字间空格、修常见误识别"""
    if not text:
        return ""
    # 去掉汉字/全角字符之间的空格
    text = re.sub(rf"(?<=[{CJK}\u3000-\u303F\uFF00-\uFFEF])\s+(?=[{CJK}\u3000-\u303F\uFF00-\uFFEF])", "", text)
    # 汉字与标点之间的空格
    text = re.sub(rf"(?<=[{CJK}])\s+(?=[:：.,，、;；])", "", text)
    # 全角标点归一
    for a, b in [("：", ":"), ("．", "."), ("，", ","), ("（", "("), ("）", ")"), ("　", " ")]:
        text = text.replace(a, b)
    # 「一」被当成连字符：250AYS 一 150 → 250AYS-150
    text = re.sub(r"(?<=[0-9A-Za-z])\s*一\s*(?=[0-9A-Za-z])", "-", text)
    # 多空格压缩
    text = re.sub(r"[ \t]{2,}", " ", text)
    return text.strip()


def ocr_image(path):
    """调用 Windows OCR；每次使用独立临时文件，避免并行调用相互覆盖。"""
    fd, out_file = tempfile.mkstemp(prefix="_ocr_out_", suffix=".txt")
    os.close(fd)
    try:
        exe = PS_EXE if os.path.exists(PS_EXE) else "powershell"
        # WinRT 的 GetFileFromPathAsync 只认 Windows 反斜杠路径
        win_path = os.path.abspath(path).replace("/", "\\")
        win_out = os.path.abspath(out_file).replace("/", "\\")
        subprocess.run(
            [exe, "-NoProfile", "-ExecutionPolicy", "Bypass",
             "-File", OCR_PS1, "-Path", win_path, "-Out", win_out],
            capture_output=True, timeout=180,
        )
        if not os.path.exists(out_file):
            return None
        with open(out_file, encoding="utf-8-sig", errors="ignore") as f:
            raw = f.read().splitlines()
        lines = [clean_text(l) for l in raw if l.strip()]
        if lines and lines[0] == "ERROR:NO_OCR_ENGINE":
            return None
        return lines
    except Exception:
        return None
    finally:
        try:
            os.remove(out_file)
        except FileNotFoundError:
            pass


def extract_pdf(path, max_pages=3, render_pages=False):
    """返回 {text, engine, pages, pages_png?}
    render_pages=True 时，即使有文字层也把前几页渲染成 PNG（供视觉模型使用）
    """
    import pymupdf
    doc = pymupdf.open(path)
    texts = []
    pngs = []
    n = min(len(doc), max_pages)
    for i in range(n):
        page = doc[i]
        texts.append(page.get_text("text").strip())
        if render_pages:
            pix = page.get_pixmap(dpi=150)
            out = os.path.join(tempfile.gettempdir(), f"_pdfpage_{os.getpid()}_{i}.png")
            pix.save(out)
            pngs.append(out)

    full = "\n".join([t for t in texts if t])
    res = {"pages": n, "page_texts": texts}
    if len(full) >= 20:
        res.update({"text": full, "engine": "pymupdf"})
    else:
        # 无文字层：OCR 兜底（本地），同时给出渲染图供视觉模型
        ocr_lines = []
        for i in range(n):
            if i < len(pngs):
                continue
            pix = doc[i].get_pixmap(dpi=200)
            out = os.path.join(tempfile.gettempdir(), f"_pdfpage_{os.getpid()}_{i}.png")
            pix.save(out)
            pngs.append(out)
        ocr_pages = []
        for p in pngs:
            lines = ocr_image(p)
            page_text = "\n".join(lines) if lines else ""
            ocr_pages.append(page_text)
            if lines:
                ocr_lines.extend(lines)
        res.update({"text": "\n".join(ocr_lines), "engine": "ocr" if ocr_lines else "none",
                    "page_texts": ocr_pages})
    if pngs:
        res["pages_png"] = pngs
    return res


def main():
    if len(sys.argv) < 2:
        print(json.dumps({"ok": False, "error": "缺少文件路径"}, ensure_ascii=False))
        return
    path = sys.argv[1]
    max_pages = 3
    if "--max-pages" in sys.argv:
        try:
            max_pages = int(sys.argv[sys.argv.index("--max-pages") + 1])
        except Exception:
            pass

    if not os.path.exists(path):
        print(json.dumps({"ok": False, "error": "文件不存在: " + path}, ensure_ascii=False))
        return

    ext = os.path.splitext(path)[1].lower()
    render = "--render" in sys.argv
    try:
        if ext == ".pdf":
            r = extract_pdf(path, max_pages, render_pages=render)
            print(json.dumps({"ok": bool(r.get("text")) or bool(r.get("pages_png")),
                              "kind": "pdf", **r}, ensure_ascii=False))
        elif ext in (".png", ".jpg", ".jpeg", ".bmp", ".gif", ".webp"):
            lines = ocr_image(path)
            if lines is None:
                print(json.dumps({"ok": False, "kind": "image",
                                  "error": "Windows OCR 不可用（系统未安装中文 OCR 语言包）"},
                                 ensure_ascii=False))
                return
            text = "\n".join(lines)
            print(json.dumps({"ok": bool(text), "kind": "image", "text": text,
                              "engine": "windows-ocr", "pages": 1}, ensure_ascii=False))
        else:
            print(json.dumps({"ok": False, "kind": "other",
                              "error": "不支持的文件类型: " + ext}, ensure_ascii=False))
    except Exception as e:
        print(json.dumps({"ok": False, "error": f"{type(e).__name__}: {e}"}, ensure_ascii=False))


if __name__ == "__main__":
    main()

# -*- coding: utf-8 -*-
import importlib.util
import os
from pathlib import Path
from concurrent.futures import ThreadPoolExecutor
from threading import Barrier, Lock
import unittest
from unittest.mock import patch

import pymupdf


SCRIPT_PATH = Path(__file__).with_name("extract_text.py")
SPEC = importlib.util.spec_from_file_location("extract_text_under_test", SCRIPT_PATH)
extract_text = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(extract_text)


class FakePixmap:
    def save(self, path):
        Path(path).write_bytes(b"controlled-png")


class FakePage:
    def get_text(self, mode):
        return ""

    def get_pixmap(self, dpi):
        return FakePixmap()


class FakeScannedDocument:
    def __init__(self, pages):
        self._pages = [FakePage() for _ in range(pages)]

    def __len__(self):
        return len(self._pages)

    def __getitem__(self, index):
        return self._pages[index]


class ExtractTextRegressionTest(unittest.TestCase):
    def test_scanned_pdf_renders_and_recognizes_every_page(self):
        rendered = []

        def controlled_ocr(path):
            rendered.append(path)
            page_no = int(Path(path).stem.rsplit("_", 1)[1]) + 1
            return [f"OCR PAGE {page_no}"]

        with patch("pymupdf.open", return_value=FakeScannedDocument(3)), \
                patch.object(extract_text, "ocr_image", side_effect=controlled_ocr):
            result = extract_text.extract_pdf("controlled-scan.pdf", max_pages=3)

        self.assertEqual(3, len(rendered))
        self.assertEqual(["OCR PAGE 1", "OCR PAGE 2", "OCR PAGE 3"], result["page_texts"])
        self.assertEqual("OCR PAGE 1\nOCR PAGE 2\nOCR PAGE 3", result["text"])
        for path in result["pages_png"]:
            os.remove(path)

    def test_parallel_ocr_calls_use_isolated_output_files(self):
        output_paths = []
        lock = Lock()
        both_calls_started = Barrier(2)

        def controlled_run(command, capture_output, timeout):
            output_path = command[command.index("-Out") + 1]
            source_name = Path(command[command.index("-Path") + 1]).stem
            with lock:
                output_paths.append(output_path)
            both_calls_started.wait(timeout=2)
            Path(output_path).write_text(source_name, encoding="utf-8")
            return object()

        try:
            with patch.object(extract_text.subprocess, "run", side_effect=controlled_run):
                with ThreadPoolExecutor(max_workers=2) as pool:
                    first = pool.submit(extract_text.ocr_image, "first.png")
                    second = pool.submit(extract_text.ocr_image, "second.png")
                    results = [first.result(timeout=5), second.result(timeout=5)]

            self.assertEqual(2, len(set(output_paths)), output_paths)
            self.assertEqual([["first"], ["second"]], sorted(results))
        finally:
            for path in output_paths:
                if os.path.exists(path):
                    os.remove(path)


if __name__ == "__main__":
    unittest.main()

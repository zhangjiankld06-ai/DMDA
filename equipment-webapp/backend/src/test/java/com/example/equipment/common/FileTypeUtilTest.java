package com.example.equipment.common;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FileTypeUtilTest {

    @TempDir
    Path tempDir;

    @Test
    void detectsDocxByZipMagicAndExtension() throws Exception {
        Path file = tempDir.resolve("ledger.docx");
        Files.write(file, new byte[]{'P', 'K', 3, 4, 20, 0, 0, 0});

        assertEquals("word", FileTypeUtil.detect(file, "ledger.docx"));
    }

    @Test
    void detectsDocByOleMagicAndExtension() throws Exception {
        Path file = tempDir.resolve("legacy.doc");
        Files.write(file, new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0,
                (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1});

        assertEquals("word", FileTypeUtil.detect(file, "legacy.doc"));
    }

    @Test
    void magicAndExtensionMustBothMatchWord() throws Exception {
        Path file = tempDir.resolve("renamed.docx");
        Files.write(file, new byte[]{'P', 'K', 3, 4, 20, 0, 0, 0});

        assertEquals("other", FileTypeUtil.detect(file, "renamed.bin"));
        assertEquals("other", FileTypeUtil.detect(file, "renamed.doc"));
    }

    @Test
    void existingExcelPdfAndImageDetectionIsUnchanged() throws Exception {
        Path xlsx = tempDir.resolve("ledger.xlsx");
        Files.write(xlsx, new byte[]{'P', 'K', 3, 4, 20, 0, 0, 0});
        Path xls = tempDir.resolve("legacy.xls");
        Files.write(xls, new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, 0, 0, 0, 0});
        Path pdf = tempDir.resolve("manual.pdf");
        Files.write(pdf, "%PDF-1.7".getBytes());
        Path png = tempDir.resolve("nameplate.png");
        Files.write(png, new byte[]{(byte) 0x89, 'P', 'N', 'G', 0, 0, 0, 0});

        assertEquals("excel", FileTypeUtil.detect(xlsx, "ledger.xlsx"));
        assertEquals("excel", FileTypeUtil.detect(xls, "legacy.xls"));
        assertEquals("pdf", FileTypeUtil.detect(pdf, "manual.pdf"));
        assertEquals("image", FileTypeUtil.detect(png, "nameplate.png"));
    }
}

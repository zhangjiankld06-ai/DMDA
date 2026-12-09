package com.example.equipment.recognition.service;

import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.poifs.crypt.EncryptionInfo;
import org.apache.poi.poifs.crypt.EncryptionMode;
import org.apache.poi.poifs.crypt.Encryptor;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class WordTextExtractorTest {

    @TempDir
    Path tempDir;

    @ParameterizedTest
    @ValueSource(strings = {"docx", "doc"})
    void extractsRealBodyAndTableText(String ext) throws Exception {
        Path file = tempDir.resolve("pump-ledger." + ext);
        writeWord(file, ext, "原油泵 P-101 检维修台账", "设备名称", "原油泵", "设备编码", "P-101");

        String text = WordTextExtractor.extract(file, "pump-ledger." + ext);

        assertTrue(text.contains("原油泵 P-101 检维修台账"), "必须包含正文，实际抽取：" + text);
        assertTrue(text.contains("设备名称"), "必须包含表头单元格");
        assertTrue(text.contains("原油泵"), "必须包含表格值");
        assertTrue(text.contains("设备编码"));
        assertTrue(text.contains("P-101"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"docx", "doc"})
    void rejectsEmptyWord(String ext) throws Exception {
        Path file = tempDir.resolve("empty." + ext);
        writeWord(file, ext, "", "", "", "", "");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> WordTextExtractor.extract(file, "empty." + ext));

        assertTrue(error.getMessage().contains("未抽取到"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"docx", "doc"})
    void rejectsCorruptedWord(String ext) throws Exception {
        Path file = tempDir.resolve("broken." + ext);
        Files.writeString(file, "this is not a real Word document");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> WordTextExtractor.extract(file, "broken." + ext));

        assertTrue(error.getMessage().contains("损坏") || error.getMessage().contains("无法解析"));
    }

    @Test
    void rejectsEncryptedDocx() throws Exception {
        Path plain = tempDir.resolve("plain.docx");
        writeWord(plain, "docx", "加密正文", "设备编码", "P-101", "", "");
        Path encrypted = tempDir.resolve("encrypted.docx");
        encryptDocx(plain, encrypted, "test-password");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> WordTextExtractor.extract(encrypted, "encrypted.docx"));

        assertTrue(error.getMessage().contains("加密"));
    }

    static void writeWord(Path file, String ext, String body, String... cells) throws Exception {
        if ("docx".equals(ext)) {
            writeDocx(file, body, cells);
        } else if ("doc".equals(ext)) {
            copyDocFixture(file, body.isEmpty());
        } else {
            throw new IllegalArgumentException("unsupported test extension: " + ext);
        }
    }

    private static void writeDocx(Path file, String body, String... cells) throws Exception {
        try (XWPFDocument document = new XWPFDocument(); OutputStream out = Files.newOutputStream(file)) {
            document.createParagraph().createRun().setText(body);
            XWPFTable table = document.createTable();
            for (int i = 0; i < cells.length; i += 2) {
                XWPFTableRow row = i == 0 ? table.getRow(0) : table.createRow();
                row.getCell(0).setText(cells[i]);
                row.addNewTableCell().setText(cells[i + 1]);
            }
            document.write(out);
        }
    }

    private static void copyDocFixture(Path file, boolean empty) throws Exception {
        String resource = empty ? "/word/blank.doc" : "/word/body-table.doc";
        try (InputStream in = WordTextExtractorTest.class.getResourceAsStream(resource)) {
            assertNotNull(in, "缺少真实 DOC 测试夹具：" + resource);
            Files.copy(in, file);
        }
    }

    private static void encryptDocx(Path source, Path target, String password) throws Exception {
        ByteArrayOutputStream plainBytes = new ByteArrayOutputStream();
        try (OPCPackage pkg = OPCPackage.open(source.toFile())) {
            pkg.save(plainBytes);
        }
        try (POIFSFileSystem fs = new POIFSFileSystem(); OutputStream out = Files.newOutputStream(target)) {
            EncryptionInfo info = new EncryptionInfo(EncryptionMode.agile);
            Encryptor encryptor = info.getEncryptor();
            encryptor.confirmPassword(password);
            try (OPCPackage pkg = OPCPackage.open(new ByteArrayInputStream(plainBytes.toByteArray()));
                 OutputStream encryptedOut = encryptor.getDataStream(fs)) {
                pkg.save(encryptedOut);
            }
            fs.writeFilesystem(out);
        }
    }
}

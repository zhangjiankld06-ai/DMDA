package com.example.equipment.recognition.service;

import com.example.equipment.common.FileTypeUtil;
import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.hwpf.extractor.WordExtractor;
import org.apache.poi.poifs.filesystem.DirectoryNode;
import org.apache.poi.poifs.filesystem.FileMagic;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/** Word 正文与表格文本抽取：.docx 使用 XWPF，.doc 使用 HWPF。 */
public final class WordTextExtractor {

    private WordTextExtractor() {
    }

    public static String extract(Path path, String fileName) {
        String name = fileName == null || fileName.isBlank() ? path.getFileName().toString() : fileName;
        String ext = FileTypeUtil.extOf(name);
        if (!ext.equals("docx") && !ext.equals("doc")) {
            throw new IllegalArgumentException("仅支持 .doc/.docx Word 文档：" + name);
        }

        try {
            rejectEncryptedOle(path, name);
            String text = ext.equals("docx") ? extractDocx(path) : extractDoc(path);
            String normalized = normalize(text);
            if (normalized.isBlank()) {
                throw new IllegalArgumentException("Word 文档未抽取到正文或表格文字：" + name);
            }
            return normalized;
        } catch (EncryptedDocumentException e) {
            throw new IllegalArgumentException("Word 文档已加密，无法抽取：" + name, e);
        } catch (IllegalArgumentException e) {
            if (e.getMessage() != null && e.getMessage().startsWith("Word 文档")) throw e;
            throw new IllegalArgumentException("Word 文档损坏或格式无法解析：" + name, e);
        } catch (Exception e) {
            throw new IllegalArgumentException("Word 文档损坏或格式无法解析：" + name, e);
        }
    }

    private static String extractDocx(Path path) throws Exception {
        try (InputStream in = Files.newInputStream(path);
             XWPFDocument document = new XWPFDocument(in);
             XWPFWordExtractor extractor = new XWPFWordExtractor(document)) {
            return extractor.getText();
        }
    }

    private static String extractDoc(Path path) throws Exception {
        try (InputStream in = Files.newInputStream(path);
             HWPFDocument document = new HWPFDocument(in);
             WordExtractor extractor = new WordExtractor(document)) {
            return extractor.getText();
        }
    }

    /** 加密的 OOXML 会改成 OLE 容器，不能交给 XWPF 后误报为普通损坏。 */
    private static void rejectEncryptedOle(Path path, String name) throws Exception {
        if (FileMagic.valueOf(path.toFile()) != FileMagic.OLE2) return;
        try (InputStream in = Files.newInputStream(path); POIFSFileSystem fs = new POIFSFileSystem(in)) {
            DirectoryNode root = fs.getRoot();
            if (root.hasEntryCaseInsensitive("EncryptionInfo")
                    || root.hasEntryCaseInsensitive("EncryptedPackage")) {
                throw new EncryptedDocumentException("encrypted Word document");
            }
        }
    }

    private static String normalize(String text) {
        if (text == null) return "";
        return text.replace("\r\n", "\n")
                .replace('\r', '\n')
                .replace('\u0007', '\t')
                .replace('\u000b', '\n')
                .replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "")
                .trim();
    }
}

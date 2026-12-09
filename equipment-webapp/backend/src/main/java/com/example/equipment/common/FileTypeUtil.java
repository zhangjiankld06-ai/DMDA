package com.example.equipment.common;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 文件类型识别（按文件头 magic number，不只看扩展名）
 * excel / pdf / image / word / other
 */
public final class FileTypeUtil {

    private FileTypeUtil() {
    }

    public static String extOf(String name) {
        if (name == null) return "";
        int i = name.lastIndexOf('.');
        return i < 0 ? "" : name.substring(i + 1).toLowerCase();
    }

    public static String detect(Path path, String name) {
        String ext = extOf(name);
        byte[] head = new byte[8];
        try (InputStream in = Files.newInputStream(path)) {
            int n = in.read(head);
            if (n < 4) return "other";
        } catch (IOException e) {
            return "other";
        }
        // PDF
        if (head[0] == '%' && head[1] == 'P' && head[2] == 'D' && head[3] == 'F') return "pdf";
        // ZIP 容器（xlsx/docx/pptx）
        if (head[0] == 'P' && head[1] == 'K') {
            if (ext.equals("xlsx") || ext.equals("xlsm")) return "excel";
            if (ext.equals("docx")) return "word";
            return "other";
        }
        // OLE2（老 xls/doc）
        if ((head[0] & 0xFF) == 0xD0 && (head[1] & 0xFF) == 0xCF
                && (head[2] & 0xFF) == 0x11 && (head[3] & 0xFF) == 0xE0) {
            if (ext.equals("xls")) return "excel";
            if (ext.equals("doc")) return "word";
            return "other";
        }
        // 图片
        if ((head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xD8) return "image";
        if ((head[0] & 0xFF) == 0x89 && head[1] == 'P' && head[2] == 'N' && head[3] == 'G') return "image";
        if (head[0] == 'G' && head[1] == 'I' && head[2] == 'F') return "image";
        if (head[0] == 'B' && head[1] == 'M') return "image";
        if (head[0] == 'R' && head[1] == 'I' && head[2] == 'F' && head[3] == 'F'
                && ext.equals("webp")) return "image";
        // 兜底按扩展名
        if (ext.equals("xlsx") || ext.equals("xls")) return "excel";
        if (ext.equals("pdf")) return "pdf";
        if (ext.equals("jpg") || ext.equals("jpeg") || ext.equals("png")
                || ext.equals("bmp") || ext.equals("gif") || ext.equals("webp")) return "image";
        return "other";
    }
}

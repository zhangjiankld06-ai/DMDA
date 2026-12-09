package com.example.equipment.attachment.service;

import com.example.equipment.attachment.entity.Attachment;
import com.example.equipment.attachment.repository.AttachmentRepository;
import com.example.equipment.common.FileTypeUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 附件库：PDF / 图片 / Word 等文件归档，识别链路另行抽取内容。 */
@Service
@RequiredArgsConstructor
public class AttachmentService {

    private final AttachmentRepository repo;

    private static final String DIR = "uploads/attachments";
    private static final long MAX_SIZE = 200L * 1024 * 1024; // 200MB

    public Map<String, Object> upload(MultipartFile file) throws Exception {
        String original = file.getOriginalFilename() == null ? "file" : file.getOriginalFilename();
        if (file.getSize() > MAX_SIZE) {
            throw new IllegalArgumentException("文件超过 200MB 上限：" + original);
        }
        Files.createDirectories(Paths.get(DIR));
        Path saved = Paths.get(DIR, System.currentTimeMillis() + "_" + original);
        file.transferTo(saved.toAbsolutePath());

        String sha = sha256(saved);
        String kind = FileTypeUtil.detect(saved, original);

        // 同内容文件去重：已存在则直接返回旧记录
        Attachment dup = repo.findFirstBySha256(sha).orElse(null);
        if (dup != null) {
            Files.deleteIfExists(saved);
            Map<String, Object> m = view(dup);
            m.put("duplicated", true);
            m.put("message", "该文件之前已上传过（内容完全相同），未重复入库");
            return m;
        }

        Attachment a = new Attachment();
        a.setFileName(original);
        a.setExt(FileTypeUtil.extOf(original));
        a.setSize(Files.size(saved));
        a.setSha256(sha);
        a.setKind(kind);
        a.setStoredPath(saved.toAbsolutePath().toString());
        a.setNote(noteOf(kind));
        a.setCreatedAt(LocalDateTime.now());
        repo.save(a);

        Map<String, Object> m = view(a);
        m.put("duplicated", false);
        m.put("message", a.getNote());
        return m;
    }

    private String noteOf(String kind) {
        return switch (kind) {
            case "pdf" -> "PDF 已归档（v1 不抽取内容）";
            case "image" -> "图片已归档（v1 不识别内容）";
            case "word" -> "Word 已归档，可抽取正文和表格进行识别";
            default -> "文件已归档";
        };
    }

    public List<Attachment> list() {
        return repo.findTop100ByOrderByIdDesc();
    }

    public Map<String, Object> stats() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("total", repo.count());
        m.put("pdf", repo.countByKind("pdf"));
        m.put("image", repo.countByKind("image"));
        m.put("word", repo.countByKind("word"));
        m.put("other", repo.countByKind("other"));
        return m;
    }

    public Resource download(Long id) {
        Attachment a = repo.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("附件不存在：" + id));
        Path p = Paths.get(a.getStoredPath());
        if (!Files.exists(p)) throw new IllegalArgumentException("文件已丢失：" + a.getFileName());
        return new FileSystemResource(p);
    }

    public Attachment get(Long id) {
        return repo.findById(id).orElseThrow(() -> new IllegalArgumentException("附件不存在：" + id));
    }

    private Map<String, Object> view(Attachment a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", a.getId());
        m.put("fileName", a.getFileName());
        m.put("ext", a.getExt());
        m.put("size", a.getSize());
        m.put("kind", a.getKind());
        m.put("note", a.getNote());
        m.put("createdAt", a.getCreatedAt());
        return m;
    }

    private String sha256(Path p) {
        try (InputStream in = Files.newInputStream(p)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }
}

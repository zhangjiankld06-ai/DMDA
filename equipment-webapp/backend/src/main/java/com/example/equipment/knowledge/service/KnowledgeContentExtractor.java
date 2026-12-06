package com.example.equipment.knowledge.service;

import com.example.equipment.attachment.entity.Attachment;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** 只抽取原附件文本，不修改原文件，也不调用模型补写内容。 */
@Service
public class KnowledgeContentExtractor {

    private static final int MAX_PDF_PAGES = 200;

    private final ObjectMapper objectMapper;
    private final PdfExtractionRunner pdfExtractionRunner;

    @Autowired
    public KnowledgeContentExtractor(
            ObjectMapper objectMapper,
            @Value("${knowledge.extractor.python:C:/Users/zj/.kunlunxiaozhi/binaries/python/envs/default/Scripts/python.exe}")
            String pythonExecutable,
            @Value("${knowledge.extractor.script:scripts/extract_text.py}") String scriptPath) {
        this(objectMapper, new ScriptPdfExtractionRunner(objectMapper, pythonExecutable,
                resolveScriptPath(Path.of("").toAbsolutePath(), scriptPath).toString(),
                240_000, defaultProcessFactory()));
    }

    public static Path resolveScriptPath(Path workingDirectory, String configuredPath) {
        Path configured = Path.of(configuredPath);
        if (configured.isAbsolute()) return configured.normalize();
        Path direct = workingDirectory.resolve(configured).toAbsolutePath().normalize();
        if (Files.isRegularFile(direct)) return direct;
        Path parent = workingDirectory.toAbsolutePath().getParent();
        if (parent != null) {
            Path fromParent = parent.resolve(configured).normalize();
            if (Files.isRegularFile(fromParent)) return fromParent;
        }
        return direct;
    }

    public KnowledgeContentExtractor(ObjectMapper objectMapper, String pythonExecutable, String scriptPath,
                                     long timeoutMillis, ProcessFactory processFactory) {
        this(objectMapper, new ScriptPdfExtractionRunner(
                objectMapper, pythonExecutable, scriptPath, timeoutMillis, processFactory));
    }

    public KnowledgeContentExtractor(ObjectMapper objectMapper, PdfExtractionRunner pdfExtractionRunner) {
        this.objectMapper = objectMapper;
        this.pdfExtractionRunner = pdfExtractionRunner;
    }

    private static ProcessFactory defaultProcessFactory() {
        return command -> new ProcessBuilder(command).start();
    }

    public ExtractionResult extract(Attachment attachment) {
        if (attachment == null) throw new IllegalArgumentException("附件不能为空");
        String ext = extension(attachment);
        Path path = attachment.getStoredPath() == null || attachment.getStoredPath().isBlank()
                ? null : Path.of(attachment.getStoredPath());
        try {
            ExtractionResult result = switch (ext) {
                case "txt" -> extractTxt(path);
                case "docx" -> extractDocx(path);
                case "pdf" -> extractPdf(path);
                default -> throw new IllegalArgumentException(
                        "不支持的文档格式，保留原附件但不建立索引：" + (ext.isBlank() ? "unknown" : ext));
            };
            if (result.pages().isEmpty()
                    || result.pages().stream().allMatch(page -> page.text() == null || page.text().isBlank())) {
                throw new IllegalStateException("未抽取到可用文本");
            }
            return result;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("文档内容抽取失败：" + e.getMessage(), e);
        }
    }

    private ExtractionResult extractTxt(Path path) throws Exception {
        if (path == null) throw new IllegalArgumentException("附件缺少存储路径");
        return ExtractionResult.singlePage(Files.readString(path, StandardCharsets.UTF_8));
    }

    private ExtractionResult extractDocx(Path path) throws Exception {
        if (path == null) throw new IllegalArgumentException("附件缺少存储路径");
        try (InputStream input = Files.newInputStream(path);
             XWPFDocument document = new XWPFDocument(input);
             XWPFWordExtractor extractor = new XWPFWordExtractor(document)) {
            return ExtractionResult.singlePage(extractor.getText());
        }
    }

    private ExtractionResult extractPdf(Path path) throws Exception {
        if (path == null) throw new IllegalArgumentException("附件缺少存储路径");
        Map<String, Object> output = pdfExtractionRunner.extract(path);
        if (!Boolean.TRUE.equals(output.get("ok"))) {
            throw new IllegalStateException(String.valueOf(output.getOrDefault("error", "PDF 抽取失败")));
        }
        Object pageTexts = output.get("page_texts");
        if (pageTexts instanceof List<?> list) {
            List<ExtractedPage> pages = new ArrayList<>();
            for (int i = 0; i < list.size(); i++) {
                Object text = list.get(i);
                if (text != null && !String.valueOf(text).isBlank()) {
                    pages.add(new ExtractedPage(i + 1, String.valueOf(text)));
                }
            }
            return new ExtractionResult(pages);
        }
        String text = String.valueOf(output.getOrDefault("text", ""));
        Integer pageNo = output.get("pages") instanceof Number number && number.intValue() == 1 ? 1 : null;
        return new ExtractionResult(List.of(new ExtractedPage(pageNo, text)));
    }

    private String extension(Attachment attachment) {
        String ext = attachment.getExt();
        if ((ext == null || ext.isBlank()) && attachment.getFileName() != null) {
            String name = attachment.getFileName();
            int dot = name.lastIndexOf('.');
            ext = dot >= 0 ? name.substring(dot + 1) : "";
        }
        if (ext == null) return "";
        ext = ext.trim().toLowerCase(Locale.ROOT);
        return ext.startsWith(".") ? ext.substring(1) : ext;
    }

    @FunctionalInterface
    public interface PdfExtractionRunner {
        Map<String, Object> extract(Path path) throws Exception;
    }

    @FunctionalInterface
    public interface ProcessFactory {
        Process start(List<String> command) throws IOException;
    }

    public record ExtractedPage(Integer pageNo, String text) {
    }

    public record ExtractionResult(List<ExtractedPage> pages) {
        public ExtractionResult {
            pages = List.copyOf(pages);
        }

        public static ExtractionResult singlePage(String text) {
            return new ExtractionResult(List.of(new ExtractedPage(1, text)));
        }
    }

    private static class ScriptPdfExtractionRunner implements PdfExtractionRunner {
        private final ObjectMapper objectMapper;
        private final String pythonExecutable;
        private final String scriptPath;
        private final long timeoutMillis;
        private final ProcessFactory processFactory;

        private ScriptPdfExtractionRunner(ObjectMapper objectMapper, String pythonExecutable, String scriptPath,
                                          long timeoutMillis, ProcessFactory processFactory) {
            this.objectMapper = objectMapper;
            this.pythonExecutable = pythonExecutable;
            this.scriptPath = scriptPath;
            this.timeoutMillis = timeoutMillis;
            this.processFactory = processFactory;
        }

        @Override
        public Map<String, Object> extract(Path path) throws Exception {
            Process process = processFactory.start(List.of(pythonExecutable, scriptPath, path.toString(),
                    "--max-pages", String.valueOf(MAX_PDF_PAGES)));
            CompletableFuture<String> stdoutFuture = readAsync(process.getInputStream());
            CompletableFuture<String> stderrFuture = readAsync(process.getErrorStream());
            try {
                if (!process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly();
                    throw new IllegalStateException("PDF 抽取超时，进程已销毁");
                }
                String stdout = stdoutFuture.get(5, TimeUnit.SECONDS);
                String stderr = stderrFuture.get(5, TimeUnit.SECONDS);
                if (process.exitValue() != 0) {
                    throw new IllegalStateException("PDF 抽取进程失败：" + abbreviate(stderr));
                }
                try {
                    return objectMapper.readValue(stdout.trim(), new TypeReference<>() {
                    });
                } catch (Exception e) {
                    throw new IllegalStateException("PDF 抽取结果不是合法 JSON：" + abbreviate(stdout), e);
                }
            } catch (InterruptedException e) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
                throw e;
            } catch (Exception e) {
                process.destroyForcibly();
                throw e;
            }
        }

        private CompletableFuture<String> readAsync(InputStream input) {
            return CompletableFuture.supplyAsync(() -> {
                try (InputStream stream = input) {
                    return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        }

        private String abbreviate(String value) {
            if (value == null) return "";
            String normalized = value.trim();
            return normalized.length() <= 300 ? normalized : normalized.substring(0, 300);
        }
    }
}

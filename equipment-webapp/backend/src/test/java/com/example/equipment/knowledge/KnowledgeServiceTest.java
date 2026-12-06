package com.example.equipment.knowledge;

import com.example.equipment.attachment.entity.Attachment;
import com.example.equipment.attachment.repository.AttachmentRepository;
import com.example.equipment.attachment.service.AttachmentService;
import com.example.equipment.knowledge.controller.KnowledgeController;
import com.example.equipment.knowledge.entity.KnowledgeCase;
import com.example.equipment.knowledge.entity.KnowledgeChunk;
import com.example.equipment.knowledge.entity.KnowledgeDocument;
import com.example.equipment.knowledge.repository.KnowledgeCaseRepository;
import com.example.equipment.knowledge.repository.KnowledgeChunkRepository;
import com.example.equipment.knowledge.repository.KnowledgeDocumentRepository;
import com.example.equipment.knowledge.service.KnowledgeCaseService;
import com.example.equipment.knowledge.service.KnowledgeContentExtractor;
import com.example.equipment.knowledge.service.KnowledgeDocumentService;
import com.example.equipment.knowledge.service.KnowledgeSearchService;
import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.platform.audit.PlatformAuditService;
import com.example.equipment.platform.identity.PlatformUser;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class KnowledgeServiceTest {

    private static final String PYTHON = "C:/Users/zj/.kunlunxiaozhi/binaries/python/envs/default/Scripts/python.exe";

    @TempDir
    Path tempDir;

    private final KnowledgeDocumentRepository documentRepo = mock(KnowledgeDocumentRepository.class);
    private final KnowledgeChunkRepository chunkRepo = mock(KnowledgeChunkRepository.class);
    private final KnowledgeCaseRepository caseRepo = mock(KnowledgeCaseRepository.class);
    private final AttachmentRepository attachmentRepo = mock(AttachmentRepository.class);
    private final PlatformAuditService auditService = mock(PlatformAuditService.class);
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void pendingKnowledgeNeverAppearsInCitationSearch() {
        KnowledgeCase published = caseWithStatus(11L, "PUBLISHED", "泵振动升高");
        when(caseRepo.findSearchable(7L, List.of("EXPERT"))).thenReturn(List.of(published));
        KnowledgeSearchService service = searchService(expert());

        List<Map<String, Object>> result = service.search(7L, "振动", 10);

        assertEquals(1, result.size());
        assertEquals(11L, result.get(0).get("citationId"));
        verify(caseRepo).findSearchable(7L, List.of("EXPERT"));
        verify(caseRepo, never()).findAll();
    }

    @Test
    void publishedDocumentCitationContainsPageVersionAndOriginalText() {
        KnowledgeDocument document = document(5L, "PUBLISHED", "PARSED");
        document.setVersion(3);
        KnowledgeChunk chunk = chunk(90L, 5L, 12, "转子不对中需检查联轴器");
        when(documentRepo.findSearchable(7L, List.of("EXPERT"))).thenReturn(List.of(document));
        when(chunkRepo.findByDocumentIdInOrderByDocumentIdAscChunkNoAsc(List.of(5L)))
                .thenReturn(List.of(chunk));
        KnowledgeSearchService service = searchService(expert());

        List<Map<String, Object>> result = service.search(7L, "联轴器", 10);

        assertEquals(1, result.size());
        Map<String, Object> citation = result.get(0);
        assertEquals(90L, citation.get("citationId"));
        assertEquals(5L, citation.get("documentId"));
        assertEquals(12, citation.get("pageNo"));
        assertEquals(3, citation.get("version"));
        assertTrue(String.valueOf(citation.get("excerpt")).contains("联轴器"));
        assertEquals(1, citation.get("score"));
    }

    @Test
    void directCitationContainsStableFieldsWithoutInventedText() {
        KnowledgeDocument document = document(5L, "PUBLISHED", "PARSED");
        KnowledgeChunk chunk = chunk(90L, 5L, 12, "原文：检查联轴器");
        KnowledgeSearchService service = searchService(expert());

        Map<String, Object> citation = service.citation(document, chunk);

        assertEquals(90L, citation.get("citationId"));
        assertEquals(5L, citation.get("documentId"));
        assertEquals(12, citation.get("pageNo"));
        assertEquals("原文：检查联轴器", citation.get("excerpt"));
        assertEquals(0, citation.get("score"));
        assertEquals(1, citation.get("version"));
    }

    @Test
    void searchUsesDeterministicKeywordScoresAndStableOrdering() {
        KnowledgeCase strong = caseWithStatus(11L, "PUBLISHED", "泵振动升高");
        strong.setSymptom("联轴器不对中");
        strong.setAction("停机检查");
        KnowledgeCase weak = caseWithStatus(12L, "PUBLISHED", "泵振动升高");
        weak.setSymptom("轴承温度正常");
        weak.setCause("未发现异常");
        weak.setAction("继续观察");
        when(caseRepo.findSearchable(7L, List.of("EXPERT"))).thenReturn(List.of(weak, strong));
        KnowledgeSearchService service = searchService(expert());

        List<Map<String, Object>> first = service.search(7L, "振动 联轴器", 10);
        List<Map<String, Object>> second = service.search(7L, "振动 联轴器", 10);

        assertEquals(first, second);
        assertEquals(List.of(11L, 12L), first.stream().map(item -> item.get("citationId")).toList());
        assertEquals(2, first.get(0).get("score"));
        assertEquals(1, first.get(1).get("score"));
        assertTrue(String.valueOf(first.get(0).get("excerpt")).contains("联轴器不对中"));
        assertTrue(service.search(7L, "不存在的关键词", 10).isEmpty());
        assertTrue(service.search(7L, " ", 10).isEmpty());
    }

    @Test
    void searchAppliesEquipmentAndPermissionScopeBeforeReadingChunks() {
        KnowledgeDocument document = document(5L, "PUBLISHED", "PARSED");
        when(documentRepo.findSearchable(7L, List.of("EXPERT"))).thenReturn(List.of(document));
        when(chunkRepo.findByDocumentIdInOrderByDocumentIdAscChunkNoAsc(any())).thenReturn(List.of());
        KnowledgeSearchService service = searchService(expert());

        service.search(7L, "检修", 10);

        verify(documentRepo).findSearchable(7L, List.of("EXPERT"));
        verify(caseRepo).findSearchable(7L, List.of("EXPERT"));
        verify(chunkRepo).findByDocumentIdInOrderByDocumentIdAscChunkNoAsc(List.of(5L));
        verify(documentRepo, never()).findAll();
        verify(caseRepo, never()).findAll();
        verify(chunkRepo, never()).findAll();
    }

    @Test
    void unknownUserAndEmptyEquipmentScopeFailClosedBeforeSearch() {
        KnowledgeSearchService anonymous = searchService(null);
        KnowledgeSearchService emptyExpert = searchService(new PlatformUser(
                "expert-01", "设备专家", Set.of("EXPERT"), Set.of()));
        KnowledgeSearchService emptyAdmin = searchService(new PlatformUser(
                "admin-01", "管理员", Set.of("PLATFORM_ADMIN"), Set.of()));

        assertEquals(403, statusOf(assertThrows(ResponseStatusException.class,
                () -> anonymous.search(7L, "振动", 10))));
        assertEquals(403, statusOf(assertThrows(ResponseStatusException.class,
                () -> emptyExpert.search(7L, "振动", 10))));
        assertEquals(403, statusOf(assertThrows(ResponseStatusException.class,
                () -> emptyAdmin.search(7L, "振动", 10))));
        verifyNoInteractions(documentRepo, chunkRepo, caseRepo);
    }

    @Test
    void expertCannotSearchOrReadAnotherEquipmentDocument() {
        KnowledgeDocument otherEquipment = document(5L, "PUBLISHED", "PARSED");
        otherEquipment.setEquipmentId(8L);
        when(documentRepo.findById(5L)).thenReturn(Optional.of(otherEquipment));
        KnowledgeSearchService service = searchService(expert());

        assertEquals(403, statusOf(assertThrows(ResponseStatusException.class,
                () -> service.search(8L, "检修", 10))));
        assertEquals(403, statusOf(assertThrows(ResponseStatusException.class,
                () -> service.citations(5L))));
        verify(chunkRepo, never()).findByDocumentIdOrderByChunkNoAsc(any());
        verify(chunkRepo, never()).findByDocumentIdInOrderByDocumentIdAscChunkNoAsc(any());
    }

    @Test
    void citationsRequirePublishedDocumentAndReturnOriginalChunks() {
        KnowledgeDocument document = document(5L, "PUBLISHED", "PARSED");
        KnowledgeChunk chunk = chunk(90L, 5L, 2, "第二页原文");
        when(documentRepo.findById(5L)).thenReturn(Optional.of(document));
        when(chunkRepo.findByDocumentIdOrderByChunkNoAsc(5L)).thenReturn(List.of(chunk));
        KnowledgeSearchService service = searchService(expert());

        List<Map<String, Object>> citations = service.citations(5L);

        assertEquals(1, citations.size());
        assertEquals("第二页原文", citations.get(0).get("excerpt"));
        assertEquals(2, citations.get(0).get("pageNo"));

        document.setReviewStatus("REVIEWED");
        ResponseStatusException conflict = assertThrows(ResponseStatusException.class,
                () -> service.citations(5L));
        assertEquals(409, statusOf(conflict));
    }

    @Test
    void documentAndCaseListsApplyEquipmentPermissionAndOptionalStatus() {
        KnowledgeDocument pending = document(5L, "PENDING", "PARSE_FAILED");
        pending.setParseError("PDF 第 2 页无法解析");
        KnowledgeDocument reviewed = document(6L, "REVIEWED", "PARSED");
        KnowledgeCase pendingCase = caseWithStatus(11L, "PENDING", "待审核案例");
        KnowledgeCase publishedCase = caseWithStatus(12L, "PUBLISHED", "已发布案例");
        when(documentRepo.findVisible(7L, List.of("EXPERT"))).thenReturn(List.of(pending, reviewed));
        when(documentRepo.findVisibleByReviewStatus(7L, "PENDING", List.of("EXPERT")))
                .thenReturn(List.of(pending));
        when(caseRepo.findVisible(7L, List.of("EXPERT"))).thenReturn(List.of(pendingCase, publishedCase));
        when(caseRepo.findVisibleByReviewStatus(7L, "PENDING", List.of("EXPERT")))
                .thenReturn(List.of(pendingCase));
        KnowledgeSearchService service = searchService(expert());

        List<KnowledgeDocument> documents = service.listDocuments(7L, null);
        List<KnowledgeCase> cases = service.listCases(7L, " ");

        assertEquals(2, documents.size());
        assertEquals("PDF 第 2 页无法解析", documents.get(0).getParseError());
        assertEquals(List.of(pending), service.listDocuments(7L, "PENDING"));
        assertEquals(2, cases.size());
        assertEquals(List.of(pendingCase), service.listCases(7L, "PENDING"));
        verify(documentRepo).findVisible(7L, List.of("EXPERT"));
        verify(caseRepo).findVisible(7L, List.of("EXPERT"));
        verify(documentRepo, never()).findAll();
        verify(caseRepo, never()).findAll();
    }

    @Test
    void listsFailClosedForAnonymousEmptyScopeAndForeignEquipment() {
        KnowledgeSearchService anonymous = searchService(null);
        KnowledgeSearchService emptyExpert = searchService(new PlatformUser(
                "expert-01", "设备专家", Set.of("EXPERT"), Set.of()));
        KnowledgeSearchService expert = searchService(expert());

        assertEquals(403, statusOf(assertThrows(ResponseStatusException.class,
                () -> anonymous.listDocuments(7L, null))));
        assertEquals(403, statusOf(assertThrows(ResponseStatusException.class,
                () -> emptyExpert.listCases(7L, null))));
        assertEquals(403, statusOf(assertThrows(ResponseStatusException.class,
                () -> expert.listDocuments(8L, null))));
        assertEquals(403, statusOf(assertThrows(ResponseStatusException.class,
                () -> expert.listCases(8L, null))));
        verifyNoInteractions(documentRepo, caseRepo);
    }

    @Test
    void listsRejectUnknownOrInapplicableStatusBeforeRepositoryRead() {
        KnowledgeSearchService service = searchService(expert());

        IllegalArgumentException documentStatus = assertThrows(IllegalArgumentException.class,
                () -> service.listDocuments(7L, "DELETED"));
        IllegalArgumentException caseStatus = assertThrows(IllegalArgumentException.class,
                () -> service.listCases(7L, "REVIEWED"));

        assertTrue(documentStatus.getMessage().contains("状态"));
        assertTrue(caseStatus.getMessage().contains("状态"));
        verifyNoInteractions(documentRepo, caseRepo);
    }

    @Test
    void registerExtractsTxtAsPendingWithoutChangingOriginalAttachment() throws Exception {
        Path source = tempDir.resolve("pump.txt");
        Files.writeString(source, "原油泵检修\n检查联轴器", StandardCharsets.UTF_8);
        String beforeHash = sha256(source);
        Attachment attachment = attachment(3L, "txt", source);
        when(attachmentRepo.findById(3L)).thenReturn(Optional.of(attachment));
        KnowledgeDocumentService service = documentService(expert(), extractor());

        KnowledgeDocument result = service.register(3L, 7L, "检修规程", "原油泵检修规程");

        assertEquals(100L, result.getId());
        assertEquals("PENDING", result.getReviewStatus());
        assertEquals("PARSED", result.getParseStatus());
        assertEquals("expert-01", result.getCreatedBy());
        assertEquals("EXPERT", result.getPermissionScope());
        assertEquals(1, result.getVersion());
        assertNull(result.getReviewerId());
        ArgumentCaptor<KnowledgeChunk> chunkCaptor = ArgumentCaptor.forClass(KnowledgeChunk.class);
        verify(chunkRepo).save(chunkCaptor.capture());
        assertEquals(100L, chunkCaptor.getValue().getDocumentId());
        assertEquals(1, chunkCaptor.getValue().getChunkNo());
        assertEquals(1, chunkCaptor.getValue().getPageNo());
        assertTrue(chunkCaptor.getValue().getContent().contains("检查联轴器"));
        assertEquals(beforeHash, sha256(source));
        assertEquals("txt", attachment.getExt());
        verify(auditService).audit(eq("knowledge"), eq("register"), eq("document"), eq("100"),
                isNull(), any(), eq("SUCCESS"), isNull());
    }

    @Test
    void docxExtractionUsesPoiAndReturnsOriginalText() throws Exception {
        Path source = tempDir.resolve("case.docx");
        try (XWPFDocument document = new XWPFDocument()) {
            document.createParagraph().createRun().setText("齿轮箱检修：检查轴承");
            try (var output = Files.newOutputStream(source)) {
                document.write(output);
            }
        }
        Attachment attachment = attachment(4L, "docx", source);

        KnowledgeContentExtractor.ExtractionResult result = extractor().extract(attachment);

        assertEquals(1, result.pages().size());
        assertEquals(1, result.pages().get(0).pageNo());
        assertTrue(result.pages().get(0).text().contains("检查轴承"));
    }

    @Test
    void defaultPdfScriptIsResolvableFromProjectRootAndBackendWorkingDirectories() throws Exception {
        Path projectRoot = tempDir.resolve("project");
        Path backend = projectRoot.resolve("backend");
        Path script = projectRoot.resolve("scripts").resolve("extract_text.py");
        Files.createDirectories(backend);
        Files.createDirectories(script.getParent());
        Files.writeString(script, "# test fixture");

        Path fromRoot = KnowledgeContentExtractor.resolveScriptPath(projectRoot, "scripts/extract_text.py");
        Path fromBackend = KnowledgeContentExtractor.resolveScriptPath(backend, "scripts/extract_text.py");

        assertEquals(script.toAbsolutePath().normalize(), fromRoot);
        assertEquals(script.toAbsolutePath().normalize(), fromBackend);
    }

    @Test
    void pythonOcrRegressionSuiteRunsInsideBackendTestSuite() throws Exception {
        Path testScript = KnowledgeContentExtractor.resolveScriptPath(
                Path.of("").toAbsolutePath(), "scripts/test_extract_text.py");
        Process process = new ProcessBuilder(PYTHON, testScript.toString()).start();

        assertTrue(process.waitFor(30, TimeUnit.SECONDS));
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8)
                + new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.exitValue(), output);
    }

    @Test
    void pdfExtractionReusesExistingScriptAndPreservesPageNumbers() throws Exception {
        Path source = tempDir.resolve("two-pages.pdf");
        Process create = new ProcessBuilder(PYTHON, "-c",
                "import pymupdf,sys; d=pymupdf.open(); "
                        + "p=d.new_page(); p.insert_text((72,72),'PAGE ONE PUMP ALIGNMENT CHECK'); "
                        + "p=d.new_page(); p.insert_text((72,72),'PAGE TWO BEARING INSPECTION'); "
                        + "d.save(sys.argv[1]); d.close()", source.toString()).start();
        assertEquals(0, create.waitFor(), new String(create.getErrorStream().readAllBytes(), StandardCharsets.UTF_8));
        String beforeHash = sha256(source);
        Attachment attachment = attachment(6L, "pdf", source);
        KnowledgeContentExtractor extractor = new KnowledgeContentExtractor(
                mapper, PYTHON, "scripts/extract_text.py");

        KnowledgeContentExtractor.ExtractionResult result = extractor.extract(attachment);

        assertEquals(2, result.pages().size());
        assertEquals(1, result.pages().get(0).pageNo());
        assertTrue(result.pages().get(0).text().contains("PAGE ONE"));
        assertEquals(2, result.pages().get(1).pageNo());
        assertTrue(result.pages().get(1).text().contains("PAGE TWO"));
        assertEquals(beforeHash, sha256(source));
    }

    @Test
    void pdfProcessTimeoutDestroysProcessAndRegistersParseFailed() throws Exception {
        Path source = tempDir.resolve("timeout.pdf");
        Files.write(source, new byte[]{1, 2, 3});
        Attachment attachment = attachment(6L, "pdf", source);
        when(attachmentRepo.findById(6L)).thenReturn(Optional.of(attachment));
        ControlledProcess process = new ControlledProcess(new ByteArrayInputStream(new byte[0]),
                new ByteArrayInputStream(new byte[0]), false);
        KnowledgeContentExtractor extractor = new KnowledgeContentExtractor(mapper, "python", "unused.py",
                50, command -> process);
        KnowledgeDocumentService service = documentService(expert(), extractor);

        KnowledgeDocument result = service.register(6L, 7L, "规程", "超时文档");

        assertEquals("PARSE_FAILED", result.getParseStatus());
        assertTrue(result.getParseError().contains("超时"));
        assertTrue(process.destroyed);
        verify(chunkRepo, never()).save(any());
    }

    @Test
    void pdfProcessConsumesStdoutAndStderrConcurrently() throws Exception {
        CyclicBarrier bothStreamsBeingRead = new CyclicBarrier(2);
        String json = "{\"ok\":true,\"pages\":1,\"page_texts\":[\"PDF TEXT\"],\"text\":\"PDF TEXT\"}";
        CoordinatedInputStream stdout = new CoordinatedInputStream(
                json.getBytes(StandardCharsets.UTF_8), bothStreamsBeingRead);
        CoordinatedInputStream stderr = new CoordinatedInputStream(
                "warning".getBytes(StandardCharsets.UTF_8), bothStreamsBeingRead);
        ControlledProcess process = new ControlledProcess(stdout, stderr, true);
        KnowledgeContentExtractor extractor = new KnowledgeContentExtractor(mapper, "python", "unused.py",
                1000, command -> process);
        Path source = tempDir.resolve("streams.pdf");
        Files.write(source, new byte[]{1});

        KnowledgeContentExtractor.ExtractionResult result = extractor.extract(attachment(6L, "pdf", source));

        assertEquals("PDF TEXT", result.pages().get(0).text());
        assertTrue(process.waitCalled);
        assertTrue(stdout.consumed);
        assertTrue(stderr.consumed);
    }

    @Test
    void unsupportedOrFailedExtractionIsParseFailedAndCannotPublish() throws Exception {
        Path source = tempDir.resolve("original.xlsx");
        Files.write(source, new byte[]{1, 2, 3, 4});
        Attachment attachment = attachment(3L, "xlsx", source);
        when(attachmentRepo.findById(3L)).thenReturn(Optional.of(attachment));
        KnowledgeDocumentService service = documentService(expert(), extractor());

        KnowledgeDocument result = service.register(3L, 7L, "表格", "原始表格");

        assertEquals("PENDING", result.getReviewStatus());
        assertEquals("PARSE_FAILED", result.getParseStatus());
        assertTrue(result.getParseError().contains("不支持"));
        assertArrayEquals(new byte[]{1, 2, 3, 4}, Files.readAllBytes(source));
        verify(chunkRepo, never()).save(any());

        result.setReviewStatus("REVIEWED");
        when(documentRepo.findById(100L)).thenReturn(Optional.of(result));
        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.publish(100L));
        assertEquals(409, statusOf(error));
        assertEquals("REVIEWED", result.getReviewStatus());
        verify(auditService).auditFailure(eq("knowledge"), eq("publish"), eq("document"), eq("100"),
                any(), isNull(), contains("解析"));
    }

    @Test
    void documentReviewAndPublishUseServerIdentityAndAuditedStateMachine() {
        KnowledgeDocument document = document(5L, "PENDING", "PARSED");
        when(documentRepo.findById(5L)).thenReturn(Optional.of(document));
        KnowledgeDocumentService service = documentService(expert(), extractor());

        KnowledgeDocument reviewed = service.review(5L);
        KnowledgeDocument published = service.publish(5L);

        assertSame(document, reviewed);
        assertSame(document, published);
        assertEquals("PUBLISHED", published.getReviewStatus());
        assertEquals("expert-01", published.getReviewerId());
        assertNotNull(published.getReviewedAt());
        verify(auditService).audit(eq("knowledge"), eq("review"), eq("document"), eq("5"),
                any(), any(), eq("SUCCESS"), isNull());
        verify(auditService).audit(eq("knowledge"), eq("publish"), eq("document"), eq("5"),
                any(), any(), eq("SUCCESS"), isNull());
    }

    @Test
    void pendingDocumentCannotBePublishedAndFailureIsAudited() {
        KnowledgeDocument document = document(5L, "PENDING", "PARSED");
        when(documentRepo.findById(5L)).thenReturn(Optional.of(document));
        KnowledgeDocumentService service = documentService(expert(), extractor());

        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> service.publish(5L));

        assertEquals(409, statusOf(error));
        assertEquals("PENDING", document.getReviewStatus());
        verify(auditService).auditFailure(eq("knowledge"), eq("publish"), eq("document"), eq("5"),
                any(), isNull(), contains("REVIEWED"));
    }

    @Test
    void repeatedReviewIsAConflictAndFailureIsAudited() {
        KnowledgeDocument document = document(5L, "REVIEWED", "PARSED");
        when(documentRepo.findById(5L)).thenReturn(Optional.of(document));
        KnowledgeDocumentService service = documentService(expert(), extractor());

        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> service.review(5L));

        assertEquals(409, statusOf(error));
        verify(auditService).auditFailure(eq("knowledge"), eq("review"), eq("document"), eq("5"),
                any(), isNull(), contains("PENDING"));
    }

    @Test
    void anonymousRegistrationFailsBeforeReadingAttachmentAndIsAudited() {
        KnowledgeDocumentService service = documentService(null, extractor());

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.register(3L, 7L, "规程", "标题"));

        assertEquals(403, statusOf(error));
        verifyNoInteractions(attachmentRepo, documentRepo, chunkRepo);
        verify(auditService).auditFailure(eq("knowledge"), eq("register"), eq("document"), isNull(),
                isNull(), any(), contains("无权限"));
    }

    @Test
    void newCaseOverridesClientStatusReviewerCreatorAndPermissionScope() {
        KnowledgeCase input = caseWithStatus(99L, "PUBLISHED", "伪造标题");
        input.setEquipmentId(7L);
        input.setReviewerId("attacker");
        input.setCreatedBy("attacker");
        input.setPermissionScope("PUBLIC");
        KnowledgeCaseService service = caseService(expert());

        KnowledgeCase saved = service.saveCase(input);

        assertNull(saved.getId());
        assertEquals("PENDING", saved.getReviewStatus());
        assertNull(saved.getReviewerId());
        assertNull(saved.getReviewedAt());
        assertEquals("expert-01", saved.getCreatedBy());
        assertEquals("EXPERT", saved.getPermissionScope());
        assertNotNull(saved.getCreatedAt());
        verify(caseRepo).save(saved);
        verify(auditService).audit(eq("knowledge"), eq("register"), eq("case"), isNull(),
                isNull(), any(), eq("SUCCESS"), isNull());
    }

    @Test
    void manualCaseSourceUsesPublishedDocumentVersionAndVerifiedPage() {
        KnowledgeDocument source = document(5L, "PUBLISHED", "PARSED");
        source.setVersion(3);
        when(documentRepo.findById(5L)).thenReturn(Optional.of(source));
        when(chunkRepo.existsByDocumentIdAndPageNo(5L, 12)).thenReturn(true);
        KnowledgeCase input = caseWithStatus(null, "PUBLISHED", "有来源案例");
        input.setSourceDocumentId(5L);
        input.setSourcePageNo(12);
        input.setSourceVersion(999);
        KnowledgeCaseService service = caseService(expert());

        KnowledgeCase saved = service.saveCase(input);

        assertEquals(5L, saved.getSourceDocumentId());
        assertEquals(12, saved.getSourcePageNo());
        assertEquals(3, saved.getSourceVersion());
        verify(caseRepo).save(saved);
    }

    @Test
    void manualCaseSourceMustExistAndBePublished() {
        KnowledgeCase input = caseWithStatus(null, "PUBLISHED", "来源校验");
        input.setSourceDocumentId(5L);
        input.setSourcePageNo(1);
        when(documentRepo.findById(5L)).thenReturn(Optional.empty());
        KnowledgeCaseService service = caseService(expert());

        assertEquals(404, statusOf(assertThrows(ResponseStatusException.class,
                () -> service.saveCase(input))));

        KnowledgeDocument reviewed = document(5L, "REVIEWED", "PARSED");
        when(documentRepo.findById(5L)).thenReturn(Optional.of(reviewed));
        assertEquals(409, statusOf(assertThrows(ResponseStatusException.class,
                () -> service.saveCase(input))));
        verify(caseRepo, never()).save(any());
    }

    @Test
    void manualCaseSourceMustBeAuthorizedAndMatchCaseEquipment() {
        PlatformUser twoEquipmentExpert = new PlatformUser(
                "expert-01", "设备专家", Set.of("EXPERT"), Set.of(7L, 8L));
        KnowledgeDocument otherEquipment = document(5L, "PUBLISHED", "PARSED");
        otherEquipment.setEquipmentId(8L);
        when(documentRepo.findById(5L)).thenReturn(Optional.of(otherEquipment));
        KnowledgeCase input = caseWithStatus(null, "PUBLISHED", "设备不匹配");
        input.setSourceDocumentId(5L);
        input.setSourcePageNo(1);
        KnowledgeCaseService service = caseService(twoEquipmentExpert);

        IllegalArgumentException mismatch = assertThrows(IllegalArgumentException.class,
                () -> service.saveCase(input));

        assertTrue(mismatch.getMessage().contains("设备不匹配"));
        otherEquipment.setPermissionScope("PLATFORM_ADMIN");
        ResponseStatusException forbidden = assertThrows(ResponseStatusException.class,
                () -> service.saveCase(input));
        assertEquals(403, statusOf(forbidden));
        verify(caseRepo, never()).save(any());
    }

    @Test
    void manualCaseSourcePageMustExistInOriginalDocument() {
        KnowledgeDocument source = document(5L, "PUBLISHED", "PARSED");
        when(documentRepo.findById(5L)).thenReturn(Optional.of(source));
        when(chunkRepo.existsByDocumentIdAndPageNo(5L, 12)).thenReturn(false);
        KnowledgeCase input = caseWithStatus(null, "PUBLISHED", "页码校验");
        input.setSourceDocumentId(5L);
        input.setSourcePageNo(12);
        KnowledgeCaseService service = caseService(expert());

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.saveCase(input));

        assertTrue(error.getMessage().contains("页码"));
        verify(caseRepo, never()).save(any());
    }

    @Test
    void caseCitationsKeepRealSourceLocationOrExplicitlyReportNoDocumentSource() {
        KnowledgeCase sourced = caseWithStatus(11L, "PUBLISHED", "泵振动升高");
        sourced.setSourceDocumentId(5L);
        sourced.setSourcePageNo(12);
        sourced.setSourceVersion(3);
        KnowledgeCase unsourced = caseWithStatus(12L, "PUBLISHED", "泵振动升高");
        when(caseRepo.findSearchable(7L, List.of("EXPERT"))).thenReturn(List.of(sourced, unsourced));
        when(documentRepo.findById(5L)).thenReturn(Optional.of(document(5L, "PUBLISHED", "PARSED")));
        when(chunkRepo.findByDocumentIdAndPageNoOrderByChunkNoAsc(5L, 12))
                .thenReturn(List.of(chunk(90L, 5L, 12, "来源分块原文：停机检查联轴器")));
        KnowledgeSearchService service = searchService(expert());

        List<Map<String, Object>> result = service.search(7L, "振动", 10);

        assertEquals(12, result.get(0).get("pageNo"));
        assertEquals(3, result.get(0).get("version"));
        assertEquals("DOCUMENT", result.get(0).get("sourceStatus"));
        assertEquals("来源分块原文：停机检查联轴器", result.get(0).get("excerpt"));
        assertTrue(String.valueOf(result.get(0).get("caseSummary")).contains("联轴器不对中"));
        assertNotEquals(result.get(0).get("caseSummary"), result.get(0).get("excerpt"));
        assertNull(result.get(1).get("documentId"));
        assertNull(result.get(1).get("pageNo"));
        assertNull(result.get(1).get("version"));
        assertEquals("NO_DOCUMENT_SOURCE", result.get(1).get("sourceStatus"));
        assertEquals("无文档来源", result.get(1).get("sourceMessage"));
        assertEquals(result.get(1).get("caseSummary"), result.get(1).get("excerpt"));
    }

    @Test
    void expertCaseCitationFallsBackToSummaryForPlatformAdminSourceDocument() {
        KnowledgeCase sourced = caseWithStatus(11L, "PUBLISHED", "可见案例摘要");
        sourced.setSourceDocumentId(5L);
        sourced.setSourcePageNo(12);
        sourced.setSourceVersion(3);
        KnowledgeDocument restricted = document(5L, "PUBLISHED", "PARSED");
        restricted.setPermissionScope("PLATFORM_ADMIN");
        restricted.setTitle("管理员受限文档标题");
        when(caseRepo.findSearchable(7L, List.of("EXPERT"))).thenReturn(List.of(sourced));
        when(documentRepo.findById(5L)).thenReturn(Optional.of(restricted));
        when(chunkRepo.findByDocumentIdAndPageNoOrderByChunkNoAsc(5L, 12))
                .thenReturn(List.of(chunk(90L, 5L, 12, "管理员受限原文")));
        KnowledgeSearchService service = searchService(expert());

        Map<String, Object> citation = service.search(7L, "可见案例", 10).get(0);

        assertEquals("SOURCE_UNAVAILABLE", citation.get("sourceStatus"));
        assertEquals(citation.get("caseSummary"), citation.get("excerpt"));
        assertNull(citation.get("documentId"));
        assertNull(citation.get("pageNo"));
        assertNull(citation.get("version"));
        assertFalse(citation.toString().contains("管理员受限原文"));
        assertFalse(citation.toString().contains("管理员受限文档标题"));
        verify(chunkRepo, never()).findByDocumentIdAndPageNoOrderByChunkNoAsc(any(), any());
    }

    @Test
    void caseCitationFallsBackToSummaryWhenSourceDocumentIsNoLongerPublished() {
        KnowledgeCase sourced = caseWithStatus(11L, "PUBLISHED", "可见案例摘要");
        sourced.setSourceDocumentId(5L);
        sourced.setSourcePageNo(12);
        sourced.setSourceVersion(3);
        KnowledgeDocument unpublished = document(5L, "REVIEWED", "PARSED");
        unpublished.setTitle("取消发布文档标题");
        when(caseRepo.findSearchable(7L, List.of("EXPERT"))).thenReturn(List.of(sourced));
        when(documentRepo.findById(5L)).thenReturn(Optional.of(unpublished));
        when(chunkRepo.findByDocumentIdAndPageNoOrderByChunkNoAsc(5L, 12))
                .thenReturn(List.of(chunk(90L, 5L, 12, "取消发布文档原文")));
        KnowledgeSearchService service = searchService(expert());

        Map<String, Object> citation = service.search(7L, "可见案例", 10).get(0);

        assertEquals("SOURCE_UNAVAILABLE", citation.get("sourceStatus"));
        assertEquals(citation.get("caseSummary"), citation.get("excerpt"));
        assertNull(citation.get("documentId"));
        assertNull(citation.get("pageNo"));
        assertNull(citation.get("version"));
        assertFalse(citation.toString().contains("取消发布文档原文"));
        assertFalse(citation.toString().contains("取消发布文档标题"));
        verify(chunkRepo, never()).findByDocumentIdAndPageNoOrderByChunkNoAsc(any(), any());
    }

    @Test
    void caseReviewPublishesOnlyPendingCaseWithServerReviewer() {
        KnowledgeCase value = caseWithStatus(11L, "PENDING", "泵振动升高");
        when(caseRepo.findById(11L)).thenReturn(Optional.of(value));
        KnowledgeCaseService service = caseService(expert());

        KnowledgeCase reviewed = service.review(11L);

        assertEquals("PUBLISHED", reviewed.getReviewStatus());
        assertEquals("expert-01", reviewed.getReviewerId());
        assertNotNull(reviewed.getReviewedAt());
        verify(auditService).audit(eq("knowledge"), eq("review"), eq("case"), eq("11"),
                any(), any(), eq("SUCCESS"), isNull());

        ResponseStatusException repeated = assertThrows(ResponseStatusException.class,
                () -> service.review(11L));
        assertEquals(409, statusOf(repeated));
        verify(auditService).auditFailure(eq("knowledge"), eq("review"), eq("case"), eq("11"),
                any(), isNull(), contains("PENDING"));
    }

    @Test
    void caseWriteOutsideEquipmentScopeFailsClosed() {
        KnowledgeCase input = caseWithStatus(null, "PUBLISHED", "越权案例");
        input.setEquipmentId(8L);
        KnowledgeCaseService service = caseService(expert());

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.saveCase(input));

        assertEquals(403, statusOf(error));
        verify(caseRepo, never()).save(any());
        verify(auditService).auditFailure(eq("knowledge"), eq("register"), eq("case"), isNull(),
                isNull(), any(), contains("无权限"));
    }

    @Test
    void missingKnowledgeReturnsNotFoundWithFailureAudit() {
        when(documentRepo.findById(404L)).thenReturn(Optional.empty());
        KnowledgeDocumentService documents = documentService(expert(), extractor());
        when(caseRepo.findById(405L)).thenReturn(Optional.empty());
        KnowledgeCaseService cases = caseService(expert());

        assertEquals(404, statusOf(assertThrows(ResponseStatusException.class,
                () -> documents.review(404L))));
        assertEquals(404, statusOf(assertThrows(ResponseStatusException.class,
                () -> cases.review(405L))));
        verify(auditService).auditFailure(eq("knowledge"), eq("review"), eq("document"), eq("404"),
                isNull(), isNull(), contains("不存在"));
        verify(auditService).auditFailure(eq("knowledge"), eq("review"), eq("case"), eq("405"),
                isNull(), isNull(), contains("不存在"));
    }

    @Test
    void controllerDoesNotBindInternalCaseSourceFields() throws Exception {
        KnowledgeDocumentService documents = mock(KnowledgeDocumentService.class);
        KnowledgeCaseService cases = mock(KnowledgeCaseService.class);
        KnowledgeSearchService search = mock(KnowledgeSearchService.class);
        when(cases.saveCase(any())).thenAnswer(invocation -> invocation.getArgument(0));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new KnowledgeController(documents, cases, search)).build();

        mvc.perform(post("/api/knowledge/cases").contentType("application/json")
                        .content("{\"equipmentId\":7,\"title\":\"手工案例\",\"sourceAnomalyId\":91,"
                                + "\"sourceDraftId\":92,\"sourceVersion\":99,\"reviewStatus\":\"PUBLISHED\"}"))
                .andExpect(status().isOk());

        ArgumentCaptor<KnowledgeCase> captor = ArgumentCaptor.forClass(KnowledgeCase.class);
        verify(cases).saveCase(captor.capture());
        assertNull(captor.getValue().getSourceAnomalyId());
        assertNull(captor.getValue().getSourceDraftId());
        assertNull(captor.getValue().getSourceVersion());
        assertEquals("PENDING", captor.getValue().getReviewStatus());
    }

    @Test
    void controllerExposesAllPlannedKnowledgeRoutes() throws Exception {
        KnowledgeDocumentService documents = mock(KnowledgeDocumentService.class);
        KnowledgeCaseService cases = mock(KnowledgeCaseService.class);
        KnowledgeSearchService search = mock(KnowledgeSearchService.class);
        KnowledgeDocument document = document(5L, "PENDING", "PARSED");
        KnowledgeCase value = caseWithStatus(11L, "PENDING", "泵振动");
        when(documents.register(3L, 7L, "规程", "原油泵")).thenReturn(document);
        when(documents.review(5L)).thenReturn(document);
        when(documents.publish(5L)).thenReturn(document);
        when(search.citations(5L)).thenReturn(List.of(Map.of("citationId", 90L)));
        when(cases.saveCase(any())).thenReturn(value);
        when(cases.review(11L)).thenReturn(value);
        when(search.search(7L, "振动", 5)).thenReturn(List.of(Map.of("citationId", 11L)));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new KnowledgeController(documents, cases, search)).build();

        mvc.perform(post("/api/knowledge/documents").contentType("application/json")
                        .content("{\"attachmentId\":3,\"equipmentId\":7,\"docType\":\"规程\",\"title\":\"原油泵\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(5));
        mvc.perform(post("/api/knowledge/documents/5/review")).andExpect(status().isOk());
        mvc.perform(post("/api/knowledge/documents/5/publish")).andExpect(status().isOk());
        mvc.perform(get("/api/knowledge/documents/5/citations"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].citationId").value(90));
        mvc.perform(post("/api/knowledge/cases").contentType("application/json")
                        .content("{\"equipmentId\":7,\"title\":\"泵振动\",\"reviewStatus\":\"PUBLISHED\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(11));
        mvc.perform(post("/api/knowledge/cases/11/review")).andExpect(status().isOk());
        mvc.perform(get("/api/knowledge/cases/search?equipmentId=7&query=振动&limit=5"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].citationId").value(11));
    }

    @Test
    void controllerListsKnowledgeWithEquipmentAndOptionalStatusFilters() throws Exception {
        KnowledgeDocumentService documents = mock(KnowledgeDocumentService.class);
        KnowledgeCaseService cases = mock(KnowledgeCaseService.class);
        KnowledgeSearchService search = mock(KnowledgeSearchService.class);
        KnowledgeDocument failed = document(5L, "REVIEWED", "PARSE_FAILED");
        failed.setVersion(3);
        failed.setSource("ATTACHMENT");
        failed.setParseError("PDF 第 2 页无法解析");
        KnowledgeCase pending = caseWithStatus(11L, "PENDING", "待审核案例");
        when(search.listDocuments(7L, null)).thenReturn(List.of(failed));
        when(search.listCases(7L, "PENDING")).thenReturn(List.of(pending));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new KnowledgeController(documents, cases, search)).build();

        mvc.perform(get("/api/knowledge/documents?equipmentId=7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].reviewStatus").value("REVIEWED"))
                .andExpect(jsonPath("$[0].parseStatus").value("PARSE_FAILED"))
                .andExpect(jsonPath("$[0].parseError").value("PDF 第 2 页无法解析"))
                .andExpect(jsonPath("$[0].version").value(3))
                .andExpect(jsonPath("$[0].source").value("ATTACHMENT"));
        mvc.perform(get("/api/knowledge/cases?equipmentId=7&status=PENDING"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(11))
                .andExpect(jsonPath("$[0].reviewStatus").value("PENDING"));
        verify(search).listDocuments(7L, null);
        verify(search).listCases(7L, "PENDING");
    }

    @Test
    void controllerRejectsFractionalDocumentIdentifiers() throws Exception {
        KnowledgeDocumentService documents = mock(KnowledgeDocumentService.class);
        KnowledgeCaseService cases = mock(KnowledgeCaseService.class);
        KnowledgeSearchService search = mock(KnowledgeSearchService.class);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new KnowledgeController(documents, cases, search)).build();

        mvc.perform(post("/api/knowledge/documents").contentType("application/json")
                        .content("{\"attachmentId\":3,\"equipmentId\":7.9,\"title\":\"非法设备\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/knowledge/documents").contentType("application/json")
                        .content("{\"attachmentId\":3.2,\"equipmentId\":7,\"title\":\"非法附件\"}"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(documents, cases, search);
    }

    @Test
    void controllerRejectsFractionalCaseIdentifiers() throws Exception {
        KnowledgeDocumentService documents = mock(KnowledgeDocumentService.class);
        KnowledgeCaseService cases = mock(KnowledgeCaseService.class);
        KnowledgeSearchService search = mock(KnowledgeSearchService.class);
        when(cases.saveCase(any())).thenAnswer(invocation -> invocation.getArgument(0));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new KnowledgeController(documents, cases, search)).build();

        mvc.perform(post("/api/knowledge/cases").contentType("application/json")
                        .content("{\"equipmentId\":7.9,\"title\":\"非法设备\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/knowledge/cases").contentType("application/json")
                        .content("{\"equipmentId\":7,\"title\":\"非法页码\",\"sourceDocumentId\":5,"
                                + "\"sourcePageNo\":1.5}"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(documents, cases, search);
    }

    @Test
    void controllerReturnsExplicitNotFoundConflictAndBadRequestErrors() throws Exception {
        KnowledgeDocumentService documents = mock(KnowledgeDocumentService.class);
        KnowledgeCaseService cases = mock(KnowledgeCaseService.class);
        KnowledgeSearchService search = mock(KnowledgeSearchService.class);
        when(documents.review(404L)).thenThrow(new ResponseStatusException(
                HttpStatus.NOT_FOUND, "知识文档不存在"));
        when(documents.publish(5L)).thenThrow(new ResponseStatusException(
                HttpStatus.CONFLICT, "文档必须先审核"));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new KnowledgeController(documents, cases, search)).build();

        mvc.perform(post("/api/knowledge/documents/404/review"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.message").value("知识文档不存在"));
        mvc.perform(post("/api/knowledge/documents/5/publish"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("文档必须先审核"));
        mvc.perform(post("/api/knowledge/documents/not-a-number/review"))
                .andExpect(status().isBadRequest());
    }

    private static class CoordinatedInputStream extends ByteArrayInputStream {
        private final CyclicBarrier barrier;
        private volatile boolean consumed;

        private CoordinatedInputStream(byte[] bytes, CyclicBarrier barrier) {
            super(bytes);
            this.barrier = barrier;
        }

        @Override
        public byte[] readAllBytes() {
            try {
                barrier.await(2, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new java.io.UncheckedIOException(new IOException("stdout/stderr 未并发读取", e));
            }
            byte[] result = super.readAllBytes();
            consumed = true;
            return result;
        }
    }

    private static class ControlledProcess extends Process {
        private final InputStream stdout;
        private final InputStream stderr;
        private final boolean finishes;
        private volatile boolean waitCalled;
        private volatile boolean destroyed;

        private ControlledProcess(InputStream stdout, InputStream stderr, boolean finishes) {
            this.stdout = stdout;
            this.stderr = stderr;
            this.finishes = finishes;
        }

        @Override
        public OutputStream getOutputStream() {
            return OutputStream.nullOutputStream();
        }

        @Override
        public InputStream getInputStream() {
            return stdout;
        }

        @Override
        public InputStream getErrorStream() {
            return stderr;
        }

        @Override
        public boolean waitFor(long timeout, TimeUnit unit) {
            waitCalled = true;
            return finishes;
        }

        @Override
        public int waitFor() {
            return 0;
        }

        @Override
        public int exitValue() {
            return 0;
        }

        @Override
        public Process destroyForcibly() {
            destroyed = true;
            return this;
        }

        @Override
        public void destroy() {
            destroyed = true;
        }
    }

    private KnowledgeDocumentService documentService(PlatformUser user, KnowledgeContentExtractor extractor) {
        when(documentRepo.save(any(KnowledgeDocument.class))).thenAnswer(invocation -> {
            KnowledgeDocument value = invocation.getArgument(0);
            if (value.getId() == null) value.setId(100L);
            return value;
        });
        return new KnowledgeDocumentService(documentRepo, chunkRepo,
                new AttachmentService(attachmentRepo), extractor,
                new PlatformAccessService(() -> user), auditService);
    }

    private KnowledgeCaseService caseService(PlatformUser user) {
        when(caseRepo.save(any(KnowledgeCase.class))).thenAnswer(invocation -> invocation.getArgument(0));
        return new KnowledgeCaseService(caseRepo, documentRepo, chunkRepo,
                new PlatformAccessService(() -> user), auditService);
    }

    private KnowledgeSearchService searchService(PlatformUser user) {
        return new KnowledgeSearchService(documentRepo, chunkRepo, caseRepo,
                new PlatformAccessService(() -> user));
    }

    private KnowledgeContentExtractor extractor() {
        return new KnowledgeContentExtractor(mapper, path -> {
            throw new IllegalStateException("测试不应调用真实 PDF 进程");
        });
    }

    private KnowledgeDocument document(Long id, String reviewStatus, String parseStatus) {
        KnowledgeDocument value = new KnowledgeDocument();
        value.setId(id);
        value.setEquipmentId(7L);
        value.setTitle("原油泵检修");
        value.setVersion(1);
        value.setReviewStatus(reviewStatus);
        value.setParseStatus(parseStatus);
        value.setPermissionScope("EXPERT");
        return value;
    }

    private KnowledgeChunk chunk(Long id, Long documentId, Integer pageNo, String content) {
        KnowledgeChunk value = new KnowledgeChunk();
        value.setId(id);
        value.setDocumentId(documentId);
        value.setChunkNo(1);
        value.setPageNo(pageNo);
        value.setContent(content);
        return value;
    }

    private KnowledgeCase caseWithStatus(Long id, String status, String title) {
        KnowledgeCase value = new KnowledgeCase();
        value.setId(id);
        value.setEquipmentId(7L);
        value.setTitle(title);
        value.setSymptom("泵振动升高");
        value.setCause("联轴器不对中");
        value.setAction("检查联轴器");
        value.setReviewStatus(status);
        value.setPermissionScope("EXPERT");
        return value;
    }

    private Attachment attachment(Long id, String ext, Path path) {
        Attachment value = new Attachment();
        value.setId(id);
        value.setExt(ext);
        value.setFileName(path.getFileName().toString());
        value.setStoredPath(path.toString());
        return value;
    }

    private PlatformUser expert() {
        return new PlatformUser("expert-01", "设备专家", Set.of("EXPERT"), Set.of(7L));
    }

    private int statusOf(ResponseStatusException error) {
        return error.getStatusCode().value();
    }

    private String sha256(Path path) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path));
        return HexFormat.of().formatHex(digest);
    }
}

package com.example.equipment.platform.audit;

import com.example.equipment.platform.identity.ConfiguredIdentityProvider;
import com.example.equipment.platform.identity.PlatformUser;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PlatformAuditServiceTest {

    private final PlatformAuditLogRepository repository = mock(PlatformAuditLogRepository.class);
    private final PlatformRequestContext requestContext = new PlatformRequestContext();
    private final PlatformAuditService service = new PlatformAuditService(
            new ConfiguredIdentityProvider("expert-01", "设备专家", Set.of("EXPERT")),
            repository, new ObjectMapper(), requestContext);

    @Test
    void requestIdsAreServerGeneratedAndStableOnlyWithinOneRequest() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new AuditTwiceController(service))
                .addFilters(requestContext).build();

        mvc.perform(get("/audit-test").header("X-Request-Id", "client-request-one"))
                .andExpect(status().isOk());
        mvc.perform(get("/audit-test").header("X-Request-Id", "client-request-two"))
                .andExpect(status().isOk());

        ArgumentCaptor<PlatformAuditLog> captor = ArgumentCaptor.forClass(PlatformAuditLog.class);
        verify(repository, times(4)).save(captor.capture());
        List<PlatformAuditLog> logs = captor.getAllValues();
        assertEquals(logs.get(0).getRequestId(), logs.get(1).getRequestId());
        assertEquals(logs.get(2).getRequestId(), logs.get(3).getRequestId());
        assertNotEquals(logs.get(0).getRequestId(), logs.get(2).getRequestId());
        assertNotEquals("client-request-one", logs.get(0).getRequestId());
        assertNotEquals("client-request-two", logs.get(2).getRequestId());
    }

    @Test
    void successAuditJoinsBusinessTransactionAndFailureAuditRequiresNewTransaction() {
        RecordingTransactionManager transactionManager = new RecordingTransactionManager();
        ProxyFactory proxyFactory = new ProxyFactory(service);
        proxyFactory.addAdvice(new TransactionInterceptor(
                transactionManager, new AnnotationTransactionAttributeSource()));
        PlatformAuditService transactionalService = (PlatformAuditService) proxyFactory.getProxy();

        transactionalService.audit("knowledge", "publish", "document", "D-1",
                null, Map.of("status", "PUBLISHED"), "SUCCESS", null);
        transactionalService.auditFailure("knowledge", "publish", "document", "D-1",
                Map.of("status", "REVIEWED"), null, "business rejected");

        assertEquals(List.of(Propagation.REQUIRED.value(), Propagation.REQUIRES_NEW.value()),
                transactionManager.propagations);
        ArgumentCaptor<PlatformAuditLog> captor = ArgumentCaptor.forClass(PlatformAuditLog.class);
        verify(repository, times(2)).save(captor.capture());
        assertEquals("SUCCESS", captor.getAllValues().get(0).getResult());
        assertEquals("FAILURE", captor.getAllValues().get(1).getResult());
        assertEquals("business rejected", captor.getAllValues().get(1).getError());
    }

    @Test
    void anonymousAuditUsesExplicitSystemActor() {
        PlatformAuditService anonymousService = new PlatformAuditService(
                () -> null, repository, new ObjectMapper(), requestContext);

        anonymousService.auditFailure("agent", "promote_batch.reject", "agent_tool", null,
                null, Map.of("batchId", 1), "无权限");

        ArgumentCaptor<PlatformAuditLog> captor = ArgumentCaptor.forClass(PlatformAuditLog.class);
        verify(repository).save(captor.capture());
        assertEquals("anonymous", captor.getValue().getActorId());
        assertEquals("anonymous/system", captor.getValue().getActorName());
        assertEquals("[]", captor.getValue().getActorRolesJson());
        assertEquals("FAILURE", captor.getValue().getResult());
    }

    @RestController
    static class AuditTwiceController {
        private final PlatformAuditService auditService;

        AuditTwiceController(PlatformAuditService auditService) {
            this.auditService = auditService;
        }

        @GetMapping("/audit-test")
        Map<String, Object> auditTwice() {
            auditService.audit("knowledge", "read", "document", "D-1",
                    null, null, "SUCCESS", null);
            auditService.audit("knowledge", "read", "document", "D-2",
                    null, null, "SUCCESS", null);
            return Map.of("status", "ok");
        }
    }

    private static class RecordingTransactionManager implements PlatformTransactionManager {
        private final List<Integer> propagations = new ArrayList<>();

        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            propagations.add(definition.getPropagationBehavior());
            return new SimpleTransactionStatus();
        }

        @Override
        public void commit(TransactionStatus status) {
        }

        @Override
        public void rollback(TransactionStatus status) {
        }
    }
}

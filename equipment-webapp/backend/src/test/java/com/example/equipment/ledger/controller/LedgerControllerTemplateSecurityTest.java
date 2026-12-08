package com.example.equipment.ledger.controller;

import com.example.equipment.common.service.ResetService;
import com.example.equipment.ledger.service.BatchDeleteService;
import com.example.equipment.ledger.service.LedgerService;
import com.example.equipment.ledger.service.StandardizedExportService;
import com.example.equipment.ledger.service.StandardizedImportService;
import com.example.equipment.ledger.service.TemplateDraftService;
import com.example.equipment.ledger.service.TemplateMaintenanceService;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.*;

class LedgerControllerTemplateSecurityTest {

    @Test
    void publicMaintenanceEndpointAlwaysUsesPoolSourceEvenIfAgentIsForged() {
        TemplateMaintenanceService maintenance = mock(TemplateMaintenanceService.class);
        LedgerController controller = new LedgerController(
                mock(LedgerService.class), mock(BatchDeleteService.class), mock(StandardizedExportService.class),
                mock(StandardizedImportService.class), mock(ResetService.class),
                mock(TemplateDraftService.class), maintenance);
        Map<String, Object> field = new LinkedHashMap<>();
        field.put("type", "field");
        field.put("fieldId", 11L);
        field.put("required", true);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("source", "agent");
        body.put("changes", List.of(field));

        controller.maintainTemplate("T-1", body);

        verify(maintenance).apply(eq("T-1"), anyList(), eq("pool"));
    }

    @Test
    void deleteBatchEndpointForwardsIdAndConfirmationBodyToTransactionalService() {
        BatchDeleteService deletion = mock(BatchDeleteService.class);
        LedgerController controller = new LedgerController(
                mock(LedgerService.class), deletion, mock(StandardizedExportService.class),
                mock(StandardizedImportService.class), mock(ResetService.class),
                mock(TemplateDraftService.class), mock(TemplateMaintenanceService.class));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("batchNo", "IMP-DELETE-055");
        body.put("confirm", true);
        Map<String, Object> expected = Map.of("deletedImportBatches", 1);
        when(deletion.delete(55L, body)).thenReturn(expected);

        Map<String, Object> result = controller.deleteBatch(55L, body);

        org.junit.jupiter.api.Assertions.assertSame(expected, result);
        verify(deletion).delete(55L, body);
    }
}

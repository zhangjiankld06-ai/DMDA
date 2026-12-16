package preview;

import com.example.equipment.knowledge.extraction.KnowledgeExtractionController;
import com.example.equipment.knowledge.extraction.KnowledgeExtractionService;
import com.example.equipment.knowledge.extraction.KnowledgeRecordSource;
import com.example.equipment.platform.access.PlatformAccessService;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.List;

/** 测试类路径专用。来源权限由合成记录的 visible 字段模拟。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "dmda.r01.enabled", havingValue = "true")
@Import(KnowledgeExtractionController.class)
public class KnowledgePreviewConfig {
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Fixture(List<KnowledgeRecordSource.Entry> records) {}

    @Bean
    KnowledgeExtractionService knowledgeExtractionService(PlatformAccessService access,
                                                          ObjectMapper mapper) throws IOException {
        try (var stream = new ClassPathResource("r01/B1-records.json").getInputStream()) {
            var records = mapper.readValue(stream, Fixture.class).records();
            KnowledgeRecordSource local = (source, equipment, event) -> records.stream()
                .filter(row -> row.visible() && source.equals(row.source())
                    && equipment.equals(row.equipmentId()) && event.equals(row.eventId()))
                .toList();
            return new KnowledgeExtractionService(access, local, "P1_DEMO");
        }
    }
}

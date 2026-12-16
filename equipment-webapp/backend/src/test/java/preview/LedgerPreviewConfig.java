package preview;

import com.example.equipment.archive.LedgerPreviewController;
import com.example.equipment.archive.LedgerTemplateProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;

/** 仅隔离演示装配合成模板，不在正式应用包中提供任何默认模板。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "dmda.r01.enabled", havingValue = "true")
@Import(LedgerPreviewController.class)
public class LedgerPreviewConfig {
    @Bean
    LedgerTemplateProvider ledgerTemplates(ObjectMapper mapper) throws IOException {
        try (var input = new ClassPathResource("r01/A1-template.json").getInputStream()) {
            var template = mapper.readValue(input, LedgerTemplateProvider.Template.class);
            return device -> Optional.of(template).filter(t -> t.source().equals(device.source())
                && t.equipmentIds().contains(device.equipmentId()));
        }
    }
}

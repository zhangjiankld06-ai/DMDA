package preview;

import com.example.equipment.archive.*;
import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.platform.audit.*;
import com.example.equipment.platform.identity.ConfiguredIdentityProvider;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import java.nio.file.Files;
import java.nio.file.Path;

/** 仅测试类路径可用。无业务配置、外部模型或集成客户端。 */
@Configuration
@EnableAutoConfiguration
@EntityScan(basePackageClasses = PlatformAuditLog.class)
@EnableJpaRepositories(basePackageClasses = PlatformAuditLogRepository.class)
@Import({ArchiveController.class, ArchiveService.class, JdbcArchiveSource.class, PlatformAccessService.class,
    PlatformRequestContext.class, PlatformAuditService.class, ConfiguredIdentityProvider.class,
    LedgerPreviewConfig.class, KnowledgePreviewConfig.class})
public class ArchivePreview {
    // 在验证小数位之前保留识别结果和用料中的十进制数字，避免 Double 舍入。
    @Bean
    @ConditionalOnProperty(name = "dmda.r01.enabled", havingValue = "true")
    Jackson2ObjectMapperBuilderCustomizer exactPreviewNumbers() {
        return builder -> builder.featuresToEnable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .postConfigurer(mapper -> mapper.setConfig(mapper.getDeserializationConfig()
                .without(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)));
    }

    // 仅 R01 内存演示服务禁止提交，包括原有核对单入口。普通档案服务保留保存能力。
    @Bean
    @ConditionalOnProperty(name = "dmda.r01.enabled", havingValue = "true")
    Filter readOnlyPreview() {
        return (request, response, chain) -> {
            String method = ((HttpServletRequest) request).getMethod();
            if ("GET".equals(method) || "HEAD".equals(method)) {
                chain.doFilter(request, response);
            } else {
                var http = (HttpServletResponse) response;
                http.setHeader("Allow", "GET, HEAD");
                http.setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            }
        };
    }

    public static void main(String[] args) {
        if (args.length == 1 && "--r01".equals(args[0])) {
            SpringApplication.run(ArchivePreview.class, "--spring.config.location=classpath:/archive-preview.properties",
                "--dmda.r01.enabled=true", "--server.address=127.0.0.1", "--server.port=18162",
                "--spring.datasource.url=jdbc:h2:mem:r01_preview;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
                "--spring.web.resources.static-locations=file:../output/r01-ui/");
            return;
        }
        String database = "../output/archive-preview/dmda";
        boolean existing = Files.exists(Path.of(database + ".mv.db"));
        SpringApplication.run(ArchivePreview.class, "--spring.config.location=classpath:/archive-preview.properties",
            "--server.address=127.0.0.1", "--server.port=18161",
            "--spring.sql.init.mode=" + (existing ? "never" : "always"),
            "--spring.datasource.url=jdbc:h2:file:" + database + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE",
            "--spring.web.resources.static-locations=file:../frontend/dist/");
    }
}

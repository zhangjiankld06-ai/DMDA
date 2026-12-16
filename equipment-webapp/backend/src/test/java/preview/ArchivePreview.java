package preview;

import com.example.equipment.archive.*;
import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.platform.audit.*;
import com.example.equipment.platform.identity.ConfiguredIdentityProvider;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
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
    PlatformRequestContext.class, PlatformAuditService.class, ConfiguredIdentityProvider.class})
public class ArchivePreview {
    public static void main(String[] args) {
        String database = "../output/archive-preview/dmda";
        boolean existing = Files.exists(Path.of(database + ".mv.db"));
        SpringApplication.run(ArchivePreview.class, "--spring.config.location=classpath:/archive-preview.properties",
            "--server.address=127.0.0.1", "--server.port=18161",
            "--spring.sql.init.mode=" + (existing ? "never" : "always"),
            "--spring.datasource.url=jdbc:h2:file:" + database + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE",
            "--spring.web.resources.static-locations=file:../frontend/dist/");
    }
}

package ma.antifraud.audit;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication(scanBasePackages = {"ma.antifraud.audit", "ma.antifraud.consumers"})
@EnableScheduling
public class AuditApplication {
    public static void main(String[] args) {
        if (java.util.Arrays.asList(args).contains("--migrate")) {
            org.flywaydb.core.Flyway.configure().dataSource(System.getenv("DB_URL"), System.getenv("DB_USER"),
                System.getenv("DB_PASSWORD")).load().migrate();
            return;
        }
        SpringApplication.run(AuditApplication.class, args);
    }
}

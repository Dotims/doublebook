package dev.doublebook.auditor;

import java.nio.file.Path;
import java.time.Duration;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootApplication
@EnableScheduling
public class AuditorApplication {

  public static void main(String[] args) {
    // The file is not called application.yaml so it cannot shadow the core's on a shared classpath.
    System.setProperty("spring.config.name", "auditor");
    SpringApplication.run(AuditorApplication.class, args);
  }

  @Bean
  Auditor auditor(
      DataSource database,
      @Value("${auditor.bootstrap-servers}") String wireLogServers,
      @Value("${auditor.provider-url}") String providerUrl,
      @Value("${auditor.provider-key}") String providerKey,
      @Value("${auditor.settle-grace}") Duration settleGrace,
      @Value("${auditor.drafts-dir}") Path draftsDir,
      @Value("${auditor.gap-grace}") Duration gapGrace) {
    return new Auditor(
        database,
        new Auditor.Settings(
            wireLogServers, providerUrl, providerKey, settleGrace, draftsDir, gapGrace));
  }

  @Component
  static class Loop {

    private final Auditor auditor;

    Loop(Auditor auditor) {
      this.auditor = auditor;
    }

    @Scheduled(fixedDelayString = "${auditor.interval}")
    void check() {
      auditor.runOnce();
    }
  }

  @RestController
  @RequestMapping("/api/v1/audit")
  static class Api {

    private final Auditor auditor;

    Api(Auditor auditor) {
      this.auditor = auditor;
    }

    @GetMapping("/status")
    Auditor.Status status() {
      return auditor.status();
    }

    @GetMapping("/violations")
    java.util.List<ViolationStore.Violation> violations() {
      return auditor.violations();
    }
  }
}

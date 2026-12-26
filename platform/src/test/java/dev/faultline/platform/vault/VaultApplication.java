package dev.faultline.platform.vault;

import java.util.List;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
class VaultApplication {

  @Bean
  VaultColumns columns() {
    return new VaultColumns(
        List.of(
            new VaultColumns.Column("probe_secret", "first_enc"),
            new VaultColumns.Column("probe_secret", "second_enc")));
  }
}

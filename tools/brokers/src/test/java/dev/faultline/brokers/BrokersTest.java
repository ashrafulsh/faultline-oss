package dev.faultline.brokers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BrokersTest {

  private static final String LONG = "0123456789abcdef0123456789abcdef";

  @TempDir private Path secrets;

  @Test
  void passwordsOfKafkaAreFoundByTheirName() throws IOException {
    Files.writeString(secrets.resolve("kafka_fault"), LONG + "\n");
    Files.writeString(secrets.resolve("postgres_fault_app"), LONG);

    assertThat(Brokers.passwords(secrets, "kafka_")).isEqualTo(Map.of("fault", LONG));
  }

  @Test
  void shortOrMissingPasswordIsRefused() throws IOException {
    assertThatThrownBy(() -> Brokers.passwords(secrets, "kafka_"))
        .hasMessageContaining("no password");

    Files.writeString(secrets.resolve("kafka_fault"), "short");

    assertThatThrownBy(() -> Brokers.passwords(secrets, "kafka_"))
        .hasMessageContaining("kafka_fault");
  }

  @Test
  void definitionsOfAnEarlierStartAreNoPassword() throws IOException {
    Files.writeString(secrets.resolve("rabbitmq_fault"), LONG);
    Files.writeString(secrets.resolve("rabbitmq_definitions"), "{}");

    assertThat(Brokers.passwords(secrets, "rabbitmq_")).containsOnlyKeys("fault");
  }

  @Test
  void wrongArgumentsAreRefused() {
    assertThatThrownBy(() -> Brokers.main(new String[] {"one"})).hasMessageContaining("usage");
  }
}

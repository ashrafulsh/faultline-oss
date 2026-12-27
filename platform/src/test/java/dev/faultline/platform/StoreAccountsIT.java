package dev.faultline.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.faultline.platformtest.LocalService;
import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;

class StoreAccountsIT {

  private static final GenericContainer<?> REDIS = LocalService.REDIS.container();
  private static final GenericContainer<?> POSTGRES = LocalService.POSTGRES.container();

  @BeforeAll
  static void start() {
    Startables.deepStart(REDIS, POSTGRES).join();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "get fl:sess:sessions:1",
        "hgetall fl:sess:sessions:1",
        "set fl:sess:sessions:1 x",
        "get fl:rl:login:127.0.0.1",
        "keys *",
        "scan 0",
        "randomkey",
        "flushall",
        "config get maxmemory"
      })
  void f03T10_redisLoginOfInventoryReachesOnlyItsOwnKeys(String command) throws Exception {
    assertThat(redis("inventory", command)).contains("NOPERM");
    assertThat(redis("inventory", "set fl:one:inv:zones 1")).contains("OK");
    assertThat(redis("inventory", "get fl:one:inv:zones")).contains("1");
  }

  @Test
  void f03T10_redisWithoutALoginIsRefused() throws Exception {
    assertThat(run("redis-cli get fl:one:inv:zones")).contains("NOAUTH");
  }

  @ParameterizedTest
  @CsvSource({
    "inventory_owner, fl_fault",
    "inventory_app, fl_fault",
    "inventory_relay, fl_fault",
    "inventory_seal, fl_fault",
    "fault_owner, fl_inventory",
    "fault_app, fl_inventory",
    "fault_relay, fl_inventory",
    "fault_seal, fl_inventory",
    "inventory_app, fl_intake",
    "fault_app, fl_intake",
    "intake_owner, fl_inventory",
    "intake_app, fl_inventory",
    "intake_relay, fl_inventory",
    "intake_seal, fl_inventory",
    "intake_platform, fl_inventory",
    "intake_app, fl_fault",
    "intake_platform, fl_fault",
    "intake_registry, fl_inventory",
    "intake_registry, fl_fault",
    "fault_app, fl_keycloak"
  })
  void f03T10_loginOfAServiceCannotOpenAnotherDatabase(String login, String database)
      throws SQLException {
    String own = "fl_" + login.substring(0, login.indexOf('_'));
    try (Connection connection = open(login, own)) {
      assertThat(connection.isValid(2)).isTrue();
    }
    assertThatThrownBy(() -> open(login, database))
        .isInstanceOf(SQLException.class)
        .hasMessageContaining("permission denied for database");
  }

  private static Connection open(String login, String database) throws SQLException {
    String address = POSTGRES.getHost() + ":" + POSTGRES.getMappedPort(5432);
    return DriverManager.getConnection(
        "jdbc:postgresql://" + address + "/" + database, login, password("postgres_" + login));
  }

  private static String password(String name) {
    return POSTGRES.copyFileFromContainer(
        "/run/secrets/" + name, content -> new String(content.readAllBytes()));
  }

  private static String redis(String login, String command) throws Exception {
    return run(
        "set -f; redis-cli --no-auth-warning --user %1$s --pass \"$(cat /run/secrets/redis_%1$s)\" %2$s"
            .formatted(login, command));
  }

  private static String run(String command) throws IOException, InterruptedException {
    var answer = REDIS.execInContainer("sh", "-c", command);
    return answer.getStdout() + answer.getStderr();
  }
}

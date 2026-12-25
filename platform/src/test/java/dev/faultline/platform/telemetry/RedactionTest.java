package dev.faultline.platform.telemetry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RedactionTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "login failed, password=Zq7xW9kP and more",
        "{\"password\": \"Zq7xW9kP\"}",
        "{\"snmpCommunity\":\"a \\\" Zq7xW9kP\"}",
        "community: 'Zq7xW9kP two words'",
        "{\"apiKeys\":[\"one\",\"Zq7xW9kP\"]}",
        "session_token = Zq7xW9kP;",
        "PRIVATE-KEY=Zq7xW9kP",
        "Authorization: Bearer Zq7xW9kP.more-of_it~+/=",
        "basic Zq7xW9kPOg==",
        "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ4In0.Zq7xW9kP",
        "password=\"line one\nZq7xW9kP\"",
        "?access_token=Zq7xW9kP&next=1",
        "{\\\"password\\\":\\\"Zq7xW9kP\\\"}",
        "{\"password\":{\"value\":\"Zq7xW9kP\"}}",
        "<password>Zq7xW9kP</password>",
        "<snmp-community xmlns=\"urn:x\">Zq7xW9kP</snmp-community>",
        "password => Zq7xW9kP",
        "passwd=Zq7xW9kP",
        "pwd: Zq7xW9kP",
        "Cookie: FLSESSION=Zq7xW9kP",
        "Bearer%20eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ4In0.Zq7xW9kP"
      })
  void f04T04_secretIsReplacedWhereverItStands(String text) {
    assertThat(Redaction.clean(text)).contains("***").doesNotContain("Zq7xW9kP");
  }

  @ParameterizedTest
  @ValueSource(strings = {"amqp://fault:%s@rabbitmq:5672/faultline", "redis://u:a/%s@host"})
  void f04T04_loginInsideAnAddressIsReplaced(String address) {
    assertThat(Redaction.clean(address.formatted("Zq7xW9kP")))
        .contains("://***@")
        .doesNotContain("Zq7xW9kP");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "GET /api/inventory/v1/tenants 200",
        "a password was changed by petra.noor",
        "http://keycloak:8080/realms/faultline",
        "tenant 11111111-1111-7111-8111-111111111111 has 3 tokens"
      })
  void ordinaryTextStays(String text) {
    assertThat(Redaction.clean(text)).isEqualTo(text);
  }

  @Test
  void textThatWasMadeToBeSlowIsNotSlow() {
    long spent =
        assertTimeoutPreemptively(
            Duration.ofSeconds(60),
            () -> {
              long start = ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime();
              Redaction.clean("password".repeat(20_000));
              Redaction.clean("password=\"" + "\\\\".repeat(50_000));
              Redaction.clean("tokens=[".repeat(5_000));
              Redaction.clean("://" + "a:".repeat(50_000));
              Redaction.clean("eyJ" + "a.".repeat(50_000));
              Redaction.clean("eyJ".repeat(20_000));
              Redaction.clean("<password ".repeat(10_000));
              Redaction.clean("password={".repeat(10_000));
              return ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime() - start;
            });
    assertThat(Duration.ofNanos(spent)).isLessThan(Duration.ofSeconds(2));
  }
}

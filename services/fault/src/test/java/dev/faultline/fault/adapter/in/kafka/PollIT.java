package dev.faultline.fault.adapter.in.kafka;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.fault.FaultServices;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platformtest.RoundTrips;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.support.TransactionOperations;

@SpringBootTest(properties = "spring.kafka.listener.auto-startup=false")
@ContextConfiguration(initializers = FaultServices.class)
class PollIT {

  private static final UUID VELDMARK = UUID.fromString("11111111-1111-7111-8111-111111111111");
  private static final UUID OSTREL = UUID.fromString("22222222-2222-7222-8222-222222222222");
  private static final String USUAL = "2027-01-01T00:00:00Z";

  @Autowired private RawEventListener listener;
  @Autowired private RoundTrips roundTrips;
  @Autowired private JdbcClient database;
  @Autowired private TransactionOperations transactions;

  @Test
  void aFullPollNeedsNoMoreStatementsThanOneRecord() {
    List<String> forOne = roundTrips.during(() -> listener.receive(poll(1)));
    List<String> forFifty = roundTrips.during(() -> listener.receive(poll(50)));

    assertThat(forOne).hasSize(2);
    assertThat(forFifty).isEqualTo(forOne);
  }

  @ParameterizedTest
  @MethodSource("refusedByTheDatabase")
  void recordThatTheDatabaseWouldRefuseCostsTheOthersNothing(String text, String receivedAt) {
    List<ConsumerRecord<String, String>> poll = poll(50);
    poll.set(25, record(UUID.randomUUID(), VELDMARK, text, receivedAt));

    assertThat(roundTrips.during(() -> listener.receive(poll))).hasSize(2);
  }

  static Stream<Arguments> refusedByTheDatabase() {
    return Stream.of(
        Arguments.of("", USUAL),
        Arguments.of("x".repeat(8_193), USUAL),
        Arguments.of("nul \\u0000 inside", USUAL),
        Arguments.of("too far away", "+999999-01-01T00:00:00Z"));
  }

  @Test
  void onePollKeepsTheRecordsOfEachTenantApartAndRefusesAnUnknownTenant() {
    UUID ofVeldmark = UUID.randomUUID();
    UUID ofOstrel = UUID.randomUUID();
    UUID ofNobody = UUID.randomUUID();
    UUID ofBoth = UUID.randomUUID();

    listener.receive(
        List.of(
            record(ofNobody, UUID.randomUUID(), "line", USUAL),
            record(ofOstrel, OSTREL, "line", USUAL),
            record(ofBoth, OSTREL, "line", USUAL),
            record(ofVeldmark, VELDMARK, "line", USUAL),
            record(ofBoth, VELDMARK, "line", USUAL)));

    List<UUID> asked = List.of(ofVeldmark, ofOstrel, ofNobody, ofBoth);
    assertThat(seenBy(VELDMARK, asked)).containsExactlyInAnyOrder(ofVeldmark, ofBoth);
    assertThat(seenBy(OSTREL, asked)).containsExactlyInAnyOrder(ofOstrel, ofBoth);
  }

  private List<UUID> seenBy(UUID tenant, List<UUID> asked) {
    return TenantContext.call(
        tenant,
        () ->
            transactions.execute(
                begun ->
                    database
                        .sql("select id from slice_event where id = any(?)")
                        .param(asked.toArray(UUID[]::new))
                        .query(UUID.class)
                        .list()));
  }

  private static List<ConsumerRecord<String, String>> poll(int records) {
    return new ArrayList<>(
        Stream.generate(() -> record(UUID.randomUUID(), VELDMARK, "line", USUAL))
            .limit(records)
            .toList());
  }

  private static ConsumerRecord<String, String> record(
      UUID id, UUID tenant, String text, String receivedAt) {
    return new ConsumerRecord<>(
        "intake.raw-event.v1",
        0,
        0,
        tenant.toString(),
        """
        {"messageId":"%s","tenantId":"%s","receivedAt":"%s","rawText":"%s"}
        """
            .formatted(id, tenant, receivedAt, text));
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class Watched {

    @Bean
    static RoundTrips roundTrips() {
      return new RoundTrips();
    }
  }
}

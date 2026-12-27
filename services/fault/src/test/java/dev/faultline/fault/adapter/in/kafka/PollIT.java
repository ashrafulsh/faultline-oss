package dev.faultline.fault.adapter.in.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.faultline.fault.FaultServices;
import dev.faultline.fault.application.SliceEvents;
import dev.faultline.platform.messaging.Message;
import dev.faultline.platform.messaging.MessageRefused;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platformtest.RoundTrips;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ContextConfiguration;

@SpringBootTest
@ContextConfiguration(initializers = FaultServices.class)
class PollIT {

  private static final UUID VELDMARK = UUID.fromString("11111111-1111-7111-8111-111111111111");
  private static final String USUAL = "2027-01-01T00:00:00Z";

  @Autowired private RawEventListener listener;
  @Autowired private RoundTrips roundTrips;
  @Autowired private SliceEvents events;

  @Test
  void aFullPollNeedsNoMoreStatementsThanOneRecord() {
    List<String> forOne = tripsFor(poll(1));
    List<String> forFifty = tripsFor(poll(50));

    assertThat(forOne).hasSize(1);
    assertThat(forFifty).isEqualTo(forOne);
  }

  @Test
  void aFullPageNeedsNoMoreStatementsThanOneLine() {
    tripsFor(poll(50));

    List<String> forOne = tripsFor(() -> assertThat(events.newest(1)).hasSize(1));
    List<String> forFifty = tripsFor(() -> assertThat(events.newest(50)).hasSize(50));

    assertThat(forOne).hasSize(1);
    assertThat(forFifty).isEqualTo(forOne);
  }

  @ParameterizedTest
  @MethodSource("refusedByTheDatabase")
  void recordThatTheDatabaseWouldRefuseIsRefusedBefore(String text, String receivedAt) {
    List<Message> poll = List.of(message(text, receivedAt));

    assertThat(
            roundTrips.during(
                () ->
                    assertThatThrownBy(() -> listener.handle(poll))
                        .isInstanceOf(MessageRefused.class)))
        .isEmpty();
  }

  @Test
  void lineWithoutAMessageIsPassedOverWithoutAStatement() {
    assertThat(tripsFor(List.of(message("", USUAL)))).isEmpty();
  }

  static Stream<Arguments> refusedByTheDatabase() {
    return Stream.of(
        Arguments.of("x".repeat(8_193), USUAL),
        Arguments.of("nul \\u0000 inside", USUAL),
        Arguments.of("too far away", "+999999-01-01T00:00:00Z"));
  }

  private List<String> tripsFor(List<Message> poll) {
    return tripsFor(() -> listener.handle(poll));
  }

  private List<String> tripsFor(Runnable work) {
    return roundTrips.during(() -> TenantContext.run(VELDMARK, work));
  }

  private static List<Message> poll(int records) {
    return Stream.generate(() -> message("line", USUAL)).limit(records).toList();
  }

  private static Message message(String text, String receivedAt) {
    UUID id = UUID.randomUUID();
    return new Message(
        id,
        VELDMARK,
        "raw-event",
        3,
        Instant.parse(USUAL),
        VELDMARK + ":dev",
        """
        {"messageId":"%s","tenantId":"%s","receivedAt":"%s","syslog":{"text":"%s"}}
        """
            .formatted(id, VELDMARK, receivedAt, text));
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class Watched {

    @Bean
    static RoundTrips roundTrips() {
      return new RoundTrips();
    }
  }
}

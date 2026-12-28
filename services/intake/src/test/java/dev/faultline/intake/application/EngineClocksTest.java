package dev.faultline.intake.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import dev.faultline.intake.domain.AuthProtocol;
import dev.faultline.intake.domain.EngineClock;
import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.EngineLogin;
import dev.faultline.intake.domain.KeyExtension;
import dev.faultline.intake.domain.LocalKeys;
import dev.faultline.intake.domain.Login;
import dev.faultline.intake.domain.PrivacyProtocol;
import dev.faultline.intake.domain.Sender;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.platformtest.MovingClock;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

class EngineClocksTest {

  private static final Instant NOW = Instant.parse("2027-01-01T00:00:00Z");

  private final List<UUID> tried = new ArrayList<>();
  private final List<UUID> stored = new ArrayList<>();
  private UUID refused = UUID.randomUUID();
  private final EngineClocks clocks =
      new EngineClocks(
          new Running(),
          new Shelf(),
          null,
          new SourceTraffic(
              new RejectionWatch(new MovingClock(NOW), new SimpleMeterRegistry()),
              mock(Accounts.class),
              new MovingClock(NOW)));

  @Test
  void oneOperatorWhoseClocksAreRefusedStopsNobodyElse() {
    List<UUID> operators = Stream.generate(UUID::randomUUID).limit(20).toList();
    refused = operators.get(7);
    IntStream.range(0, 20).forEach(at -> clocks.heard(device(operators.get(at), at)));

    clocks.keep();

    assertThat(stored)
        .containsExactlyInAnyOrderElementsOf(
            operators.stream().filter(operator -> !operator.equals(refused)).toList());

    tried.clear();
    clocks.keep();
    assertThat(tried).containsExactly(refused);
  }

  private static EngineLogin device(UUID operator, int number) {
    return new EngineLogin(
        new Sender(operator, UUID.randomUUID(), null, UUID.randomUUID()),
        SourceChannel.SNMP_TRAP,
        new EngineId("80007ed905%02d".formatted(number)),
        Instant.EPOCH,
        null,
        new Login("a", "nms", AuthProtocol.SHA_256, PrivacyProtocol.AES_128, KeyExtension.STANDARD),
        new LocalKeys(new byte[32], new byte[16]));
  }

  private static final class Running implements DeviceClocks {

    @Override
    public Optional<EngineClock> of(EngineId engine) {
      return Optional.of(new EngineClock(1, 10, 10, NOW));
    }

    @Override
    public void forget(EngineId engine) {}
  }

  private final class Shelf implements ClockStore {

    @Override
    public void keep(UUID tenant, Map<EngineId, Heard> heard) {
      tried.add(tenant);
      if (tenant.equals(refused)) {
        throw new DataIntegrityViolationException("a clock below zero");
      }
      stored.add(tenant);
    }

    @Override
    public void forget(EngineId engine) {}
  }
}

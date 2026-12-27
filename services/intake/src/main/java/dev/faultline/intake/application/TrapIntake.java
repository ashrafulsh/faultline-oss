package dev.faultline.intake.application;

import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.EngineLogin;
import dev.faultline.intake.domain.Rejection;
import dev.faultline.intake.domain.Sender;
import dev.faultline.intake.domain.Snmp.Cut;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.intake.domain.SourceEvent;
import dev.faultline.intake.domain.SourceSeq;
import dev.faultline.intake.domain.Trust;
import dev.faultline.platform.Uuid7;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
public class TrapIntake {

  private static final String VERSION_2C = "version 2c";

  private final EventPublisher publisher;
  private final EngineClocks clocks;
  private final RejectionWatch watch;
  private final Quarantine quarantine;
  private final IntakeCounts counts;
  private final Clock clock;

  TrapIntake(
      EventPublisher publisher,
      EngineClocks clocks,
      RejectionWatch watch,
      Quarantine quarantine,
      IntakeCounts counts,
      Clock clock) {
    this.publisher = publisher;
    this.clocks = clocks;
    this.watch = watch;
    this.quarantine = quarantine;
    this.counts = counts;
    this.clock = clock;
  }

  public void signed(EngineLogin login, int boots, Long ticks, Cut content) {
    clocks.heard(login);
    publish(login.sender(), login.trust(), new SourceSeq(boots, ticks), content);
  }

  public void version2c(Sender sender, Long ticks, Cut content) {
    publish(sender, Trust.LOW, new SourceSeq(null, ticks), content);
  }

  private void publish(Sender sender, Trust trust, SourceSeq sequence, Cut content) {
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    counts.received(SourceChannel.SNMP_TRAP.name());
    publisher.publish(
        new SourceEvent(
            Uuid7.at(now),
            sender.tenant(),
            sender.source(),
            sender.element(),
            trust,
            SourceChannel.SNMP_TRAP,
            now,
            null,
            sequence,
            1,
            now,
            content.truncated(),
            content.snmp()));
  }

  public void rejected(Rejection reason, Optional<EngineLogin> login) {
    counts.rejected(reason);
    login.ifPresent(known -> watch.rejected(known, reason));
  }

  public void unknownSigner(
      Rejection reason, String address, EngineId engine, String user, byte[] sample) {
    counts.rejected(reason);
    quarantine.put(address, engine.hex() + "/" + user, reason, sample);
  }

  public void unregistered(String address) {
    counts.rejected(Rejection.UNREGISTERED);
    quarantine.put(address, VERSION_2C, Rejection.UNREGISTERED, null);
  }

  public void discovery() {
    counts.discovery();
  }
}

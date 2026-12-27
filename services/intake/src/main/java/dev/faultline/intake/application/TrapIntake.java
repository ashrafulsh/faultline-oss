package dev.faultline.intake.application;

import dev.faultline.intake.application.EventPublisher.Receipt;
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
  private final SeenUsers users;
  private final SourceTraffic traffic;
  private final Quarantine quarantine;
  private final IntakeCounts counts;
  private final Clock clock;

  TrapIntake(
      EventPublisher publisher,
      EngineClocks clocks,
      SeenUsers users,
      SourceTraffic traffic,
      Quarantine quarantine,
      IntakeCounts counts,
      Clock clock) {
    this.publisher = publisher;
    this.clocks = clocks;
    this.users = users;
    this.traffic = traffic;
    this.quarantine = quarantine;
    this.counts = counts;
    this.clock = clock;
  }

  public void signed(EngineLogin login, int boots, Long ticks, Cut content) {
    clocks.heard(login);
    publish(
        login.sender(),
        login.trust(),
        SourceChannel.SNMP_TRAP,
        new SourceSeq(boots, ticks),
        content,
        Receipt.NONE);
  }

  public void signedInform(EngineLogin login, Long ticks, Cut content, Receipt answer) {
    publish(
        login.sender(),
        login.trust(),
        SourceChannel.SNMP_INFORM,
        new SourceSeq(null, ticks),
        content,
        answer);
  }

  public void version2c(
      Sender sender, SourceChannel channel, Long ticks, Cut content, Receipt answer) {
    publish(sender, Trust.LOW, channel, new SourceSeq(null, ticks), content, answer);
  }

  private void publish(
      Sender sender,
      Trust trust,
      SourceChannel channel,
      SourceSeq sequence,
      Cut content,
      Receipt receipt) {
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    users.heard(sender);
    traffic.heard(sender.source());
    counts.received(channel.name());
    publisher.publish(
        new SourceEvent(
            Uuid7.at(now),
            sender.tenant(),
            sender.source(),
            sender.element(),
            trust,
            channel,
            now,
            null,
            sequence,
            1,
            now,
            content.truncated(),
            content.snmp()),
        receipt);
  }

  public void rejected(Rejection reason, Optional<EngineLogin> login) {
    counts.rejected(reason);
    login.ifPresent(known -> traffic.rejected(known, reason));
  }

  public void unknownSigner(
      Rejection reason,
      Optional<EngineLogin> login,
      String address,
      SourceChannel channel,
      EngineId engine,
      String user,
      byte[] sample) {
    rejected(reason, login);
    quarantine.put(address, channel, engine.hex() + "/" + user, reason, sample);
  }

  public void unregistered(String address, SourceChannel channel) {
    counts.rejected(Rejection.UNREGISTERED);
    quarantine.put(address, channel, VERSION_2C, Rejection.UNREGISTERED, null);
  }

  public void discovery() {
    counts.discovery();
  }
}

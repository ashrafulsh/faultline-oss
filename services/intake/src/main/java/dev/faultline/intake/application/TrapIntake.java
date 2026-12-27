package dev.faultline.intake.application;

import dev.faultline.intake.application.Arrivals.Content;
import dev.faultline.intake.application.EventPublisher.Receipt;
import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.EngineLogin;
import dev.faultline.intake.domain.Rejection;
import dev.faultline.intake.domain.Sender;
import dev.faultline.intake.domain.Snmp.Cut;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.intake.domain.SourceSeq;
import dev.faultline.intake.domain.Trust;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
public class TrapIntake {

  private static final String VERSION_2C = "version 2c";

  private final Arrivals arrivals;
  private final EngineClocks clocks;
  private final SourceTraffic traffic;
  private final Quarantine quarantine;
  private final IntakeCounts counts;

  TrapIntake(
      Arrivals arrivals,
      EngineClocks clocks,
      SourceTraffic traffic,
      Quarantine quarantine,
      IntakeCounts counts) {
    this.arrivals = arrivals;
    this.clocks = clocks;
    this.traffic = traffic;
    this.quarantine = quarantine;
    this.counts = counts;
  }

  public void signed(EngineLogin login, int boots, Long ticks, Cut content) {
    clocks.heard(login);
    accept(
        login.sender(),
        login.trust(),
        SourceChannel.SNMP_TRAP,
        new SourceSeq(boots, ticks),
        content,
        Receipt.NONE);
  }

  public void signedInform(EngineLogin login, Long ticks, Cut content, Receipt answer) {
    accept(
        login.sender(),
        login.trust(),
        SourceChannel.SNMP_INFORM,
        new SourceSeq(null, ticks),
        content,
        answer);
  }

  public void version2c(
      Sender sender, SourceChannel channel, Long ticks, Cut content, Receipt answer) {
    accept(sender, Trust.LOW, channel, new SourceSeq(null, ticks), content, answer);
  }

  private void accept(
      Sender sender,
      Trust trust,
      SourceChannel channel,
      SourceSeq sequence,
      Cut cut,
      Receipt receipt) {
    arrivals.accept(
        arrivals.now(),
        sender,
        trust,
        channel,
        new Content(null, sequence, cut.truncated(), cut.snmp(), null),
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

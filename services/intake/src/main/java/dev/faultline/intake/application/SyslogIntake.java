package dev.faultline.intake.application;

import dev.faultline.intake.application.Arrivals.Content;
import dev.faultline.intake.application.EventPublisher.Receipt;
import dev.faultline.intake.domain.QuarantinedEvent;
import dev.faultline.intake.domain.RawText;
import dev.faultline.intake.domain.Registry;
import dev.faultline.intake.domain.Rejection;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.intake.domain.SourceSeq;
import dev.faultline.intake.domain.SyslogLine;
import dev.faultline.intake.domain.SyslogSource;
import dev.faultline.intake.domain.Trust;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public class SyslogIntake {

  private static final String NO_HOST = "-";
  private static final Pattern NOT_PRINTABLE = Pattern.compile("[^\\x21-\\x7E]");
  private static final SourceSeq NO_SEQUENCE = new SourceSeq(null, null);

  private final LiveRegistry sources;
  private final Arrivals arrivals;
  private final Quarantine quarantine;
  private final IntakeCounts counts;

  SyslogIntake(
      LiveRegistry sources, Arrivals arrivals, Quarantine quarantine, IntakeCounts counts) {
    this.sources = sources;
    this.arrivals = arrivals;
    this.quarantine = quarantine;
    this.counts = counts;
  }

  public void receive(String address, byte[] datagram, int length) {
    RawText.from(datagram, length).ifPresent(raw -> receive(address, raw, datagram, length));
  }

  private void receive(String address, RawText raw, byte[] datagram, int length) {
    SyslogLine line = SyslogLine.parse(raw.text());
    String host = line.content().host() == null ? NO_HOST : line.content().host();
    Registry registry = sources.current();
    registry
        .syslog(host, address)
        .ifPresentOrElse(
            source -> accept(source, line, raw.truncated()),
            () -> {
              Rejection reason =
                  registry.isElsewhere(host, address)
                      ? Rejection.ADDRESS_MISMATCH
                      : Rejection.UNREGISTERED;
              counts.rejected(reason);
              quarantine.put(
                  address,
                  SourceChannel.SYSLOG_UDP,
                  NOT_PRINTABLE.matcher(host).replaceAll("?"),
                  reason,
                  Arrays.copyOf(datagram, Math.min(length, QuarantinedEvent.MOST_SAMPLE_BYTES)));
            });
  }

  private void accept(SyslogSource source, SyslogLine line, boolean isTruncated) {
    Instant now = arrivals.now();
    Instant time = line.time(now, source.zone());
    arrivals.accept(
        now,
        source.sender(),
        Trust.LOW,
        SourceChannel.SYSLOG_UDP,
        new Content(
            time == null ? null : time.truncatedTo(ChronoUnit.MICROS),
            NO_SEQUENCE,
            isTruncated,
            null,
            line.content()),
        Receipt.NONE);
  }
}

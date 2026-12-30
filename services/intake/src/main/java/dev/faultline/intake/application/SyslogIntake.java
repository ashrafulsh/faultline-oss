package dev.faultline.intake.application;

import dev.faultline.intake.application.Arrivals.Content;
import dev.faultline.intake.application.EventPublisher.Receipt;
import dev.faultline.intake.domain.Anchors.Device;
import dev.faultline.intake.domain.QuarantinedEvent;
import dev.faultline.intake.domain.RawText;
import dev.faultline.intake.domain.Registry;
import dev.faultline.intake.domain.Rejection;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.intake.domain.SourceSeq;
import dev.faultline.intake.domain.SyslogLine;
import dev.faultline.intake.domain.SyslogSource;
import dev.faultline.intake.domain.Trust;
import dev.faultline.platform.Uuid7;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public class SyslogIntake {

  private static final String NO_HOST = "-";
  private static final Pattern NOT_PRINTABLE = Pattern.compile("[^\\x21-\\x7E]");
  private static final SourceSeq NO_SEQUENCE = new SourceSeq(null, null, null, null);

  private final LiveRegistry sources;
  private final Arrivals arrivals;
  private final Quarantine quarantine;
  private final Strangers strangers;
  private final IntakeCounts counts;
  private final Accounts accounts;

  SyslogIntake(
      LiveRegistry sources,
      Arrivals arrivals,
      Quarantine quarantine,
      Strangers strangers,
      IntakeCounts counts,
      Accounts accounts) {
    this.sources = sources;
    this.arrivals = arrivals;
    this.quarantine = quarantine;
    this.strangers = strangers;
    this.counts = counts;
    this.accounts = accounts;
  }

  public void receive(String address, byte[] datagram, int length) {
    RawText.from(datagram, length)
        .ifPresentOrElse(
            raw -> receive(address, raw, datagram, length), () -> accounts.rejected(null));
  }

  public Optional<Device> deviceOf(List<X509Certificate> chain) {
    return sources.current().anchors().deviceOf(chain, arrivals.now());
  }

  public void receive(String address, Device device, byte[] frame) {
    RawText.from(frame, frame.length)
        .map(raw -> SyslogLine.parse(raw.text()))
        .ifPresent(
            line ->
                sources
                    .current()
                    .tls(device)
                    .ifPresentOrElse(
                        source -> accept(source, SourceChannel.SYSLOG_TLS, line, false),
                        () ->
                            refuse(
                                address,
                                SourceChannel.SYSLOG_TLS,
                                device.commonName(),
                                Rejection.UNREGISTERED,
                                frame,
                                frame.length)));
  }

  private void receive(String address, RawText raw, byte[] datagram, int length) {
    SyslogLine line = SyslogLine.parse(raw.text());
    String host = line.content().host() == null ? NO_HOST : line.content().host();
    Registry registry = sources.current();
    registry
        .syslog(host, address)
        .ifPresentOrElse(
            source -> accept(source, SourceChannel.SYSLOG_UDP, line, raw.truncated()),
            () ->
                refuse(
                    address,
                    SourceChannel.SYSLOG_UDP,
                    host,
                    registry.isElsewhere(host, address)
                        ? Rejection.ADDRESS_MISMATCH
                        : Rejection.UNREGISTERED,
                    datagram,
                    length));
  }

  private void refuse(
      String address,
      SourceChannel channel,
      String name,
      Rejection reason,
      byte[] bytes,
      int length) {
    accounts.rejected(null);
    if (!strangers.mayCome()) {
      counts.rejected(Rejection.UNREGISTERED_LIMIT);
      return;
    }
    counts.rejected(reason);
    quarantine.put(
        address,
        channel,
        NOT_PRINTABLE.matcher(name).replaceAll("?"),
        reason,
        Arrays.copyOf(bytes, Math.min(length, QuarantinedEvent.MOST_SAMPLE_BYTES)));
  }

  private void accept(
      SyslogSource source, SourceChannel channel, SyslogLine line, boolean isTruncated) {
    Instant now = arrivals.now();
    Instant time = line.time(now, source.zone());
    arrivals.accept(
        now,
        source.sender(),
        channel == SourceChannel.SYSLOG_TLS ? Trust.HIGH : Trust.LOW,
        channel,
        new Content(
            Uuid7.at(now),
            time == null ? null : time.truncatedTo(ChronoUnit.MICROS),
            NO_SEQUENCE,
            isTruncated,
            null,
            line.content(),
            null),
        Receipt.NONE);
  }
}

package dev.faultline.intake.application;

import dev.faultline.intake.application.RegistryStore.Ending;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

@Component
public class EndingCertificates {

  private static final Logger LOG = LoggerFactory.getLogger(EndingCertificates.class);
  private static final Duration EARLY = Duration.ofDays(14);

  private final RegistryStore store;
  private final Clock clock;
  private final AtomicInteger authorities;
  private final AtomicInteger devices;
  private final AtomicInteger server;

  EndingCertificates(RegistryStore store, Clock clock, MeterRegistry metrics) {
    this.store = store;
    this.clock = clock;
    authorities = gauge(metrics, "authority");
    devices = gauge(metrics, "device");
    server = gauge(metrics, "server");
  }

  private static AtomicInteger gauge(MeterRegistry metrics, String kind) {
    return metrics.gauge(
        "faultline.intake.certificates.ending", Tags.of("kind", kind), new AtomicInteger());
  }

  @Scheduled(fixedDelay = 60, initialDelay = 1, timeUnit = TimeUnit.MINUTES)
  public void look() {
    try {
      List<Ending> ending = store.ending(clock.instant().plus(EARLY));
      authorities.set(ending.size());
      ending.forEach(
          one ->
              LOG.warn(
                  "the certificate of the authority {} of operator {} ends at {}",
                  one.authority(),
                  one.tenant(),
                  one.notAfter()));
    } catch (DataAccessException | TransactionException notNow) {
      LOG.warn("authorities that end soon are looked for in an hour: {}", notNow.toString());
    }
  }

  public boolean isSoon(Instant end) {
    return end.isBefore(clock.instant().plus(EARLY));
  }

  public void devices(int ending) {
    devices.set(ending);
  }

  public void server(Instant end) {
    server.set(isSoon(end) ? 1 : 0);
  }
}

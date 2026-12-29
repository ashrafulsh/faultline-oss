package dev.faultline.intake.adapter.out.proc;

import dev.faultline.intake.application.SocketQueues;
import dev.faultline.intake.domain.UdpTable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class ProcSocketQueues implements SocketQueues {

  private static final Logger LOG = LoggerFactory.getLogger(ProcSocketQueues.class);

  private final Path net;
  private final Clock clock;
  private final Set<Integer> ports = ConcurrentHashMap.newKeySet();
  private Instant emptyAt;
  private boolean isTold;

  ProcSocketQueues(@Value("${faultline.net-tables:/proc/net}") Path net, Clock clock) {
    this.net = net;
    this.clock = clock;
    emptyAt = clock.instant();
  }

  @Override
  public void watch(int port) {
    ports.add(port);
  }

  @Override
  public synchronized Instant emptyAt() {
    look();
    return emptyAt;
  }

  @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.SECONDS)
  synchronized void look() {
    Instant now = clock.instant();
    if (UdpTable.of(rows()).isEmptyAt(ports)) {
      emptyAt = now;
    }
  }

  private List<String> rows() {
    List<String> rows = new ArrayList<>();
    try {
      for (String table : List.of("udp", "udp6")) {
        Path file = net.resolve(table);
        if (Files.exists(file)) {
          rows.addAll(Files.readAllLines(file));
        }
      }
    } catch (IOException unreadable) {
      if (!isTold) {
        LOG.warn("the queues of the sockets cannot be read: {}", unreadable.toString());
      }
      isTold = true;
    }
    return rows;
  }
}

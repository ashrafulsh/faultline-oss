package dev.faultline.intake.adapter.out.proc;

import dev.faultline.intake.application.FairRoom;
import dev.faultline.intake.application.SocketQueues;
import dev.faultline.intake.domain.UdpTable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
  private final Map<Integer, Long> dropsPerPort = new HashMap<>();
  private final Set<FairRoom> rooms = new HashSet<>();
  private long drops;
  private Instant emptyAt;
  private boolean isTold;

  ProcSocketQueues(@Value("${faultline.net-tables:/proc/net}") Path net, Clock clock) {
    this.net = net;
    this.clock = clock;
    emptyAt = clock.instant();
  }

  @Override
  public synchronized void watch(int port, FairRoom room) {
    if (!UdpTable.of(rows()).has(port)) {
      throw new IllegalStateException(
          "cannot see socket drops: port " + port + " stands in no table of " + net);
    }
    dropsPerPort.put(port, 0L);
    rooms.add(room);
  }

  @Override
  public synchronized Instant emptyAt() {
    look();
    return emptyAt;
  }

  @Override
  public synchronized long drops() {
    look();
    return drops + rooms.stream().mapToLong(FairRoom::drops).sum();
  }

  @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.SECONDS)
  synchronized void look() {
    Instant now = clock.instant();
    UdpTable table = UdpTable.of(rows());
    if (table.isEmptyAt(dropsPerPort.keySet()) && rooms.stream().allMatch(FairRoom::isEmpty)) {
      emptyAt = now;
    }
    dropsPerPort.replaceAll(
        (port, before) -> {
          long all = table.dropsAt(port);
          drops += Math.max(0, all - before);
          return Math.max(all, before);
        });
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

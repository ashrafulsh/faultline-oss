package dev.faultline.intake.adapter.out.kafka;

import dev.faultline.intake.application.Accounts;
import dev.faultline.intake.application.IntakeCounts;
import dev.faultline.intake.application.RunStore;
import dev.faultline.intake.application.SpoolGauge;
import dev.faultline.intake.application.SpoolPosition;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.intake.domain.SourceEvent;
import dev.faultline.intake.domain.TokenBucket;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

@Component
class Spools implements SpoolGauge {

  static final int MOST_LANES = 32;

  private static final Logger LOG = LoggerFactory.getLogger(Spools.class);
  private static final String COMMON = "common";
  private static final int SECONDS_OF_BURST = 10;

  private final Spool.Tools tools;
  private final RunStore runs;
  private final String instance;
  private final Path folder;
  private final SpoolRoom room;
  private final SpoolRoom roomOfNoisySources;
  private final long mostBytes;
  private final int perSecond;
  private final int vesPerSecond;
  private final Map<UUID, TokenBucket> quotas = new ConcurrentHashMap<>();
  private final Map<UUID, Spool> own = new ConcurrentHashMap<>();
  private final Map<String, SpoolPosition> positions = new HashMap<>();
  private boolean isKnown;
  private @Nullable Spool common;

  Spools(
      KafkaTemplate<String, String> kafka,
      EventRecords records,
      Accounts accounts,
      IntakeCounts counts,
      RunStore runs,
      MeterRegistry metrics,
      @Value("${faultline.snmp.instance}") String instance,
      @Value("${faultline.spool.folder}") Path folder,
      @Value("${faultline.spool.most-bytes}") long mostBytes,
      @Value("${faultline.fair-share.per-second}") int perSecond,
      @Value("${faultline.fair-share.ves-per-second}") int vesPerSecond) {
    tools = new Spool.Tools(kafka, records, accounts, counts);
    this.runs = runs;
    this.instance = instance;
    this.folder = folder;
    room = new SpoolRoom(mostBytes, null);
    roomOfNoisySources = new SpoolRoom(mostBytes / 2, room);
    this.mostBytes = mostBytes;
    this.perSecond = perSecond;
    this.vesPerSecond = vesPerSecond;
    metrics.gauge("faultline.intake.spool.bytes", room, SpoolRoom::used);
    metrics.gauge("faultline.intake.spool.lanes", this, Spools::active);
  }

  Spool open(BooleanSupplier isDirect) {
    if (!isKnown) {
      positions.putAll(runs.positions(instance));
      isKnown = true;
    }
    Spool opened = new Spool(tools, COMMON, folder, room, positionOf(COMMON), null, () -> true);
    common = opened;
    for (UUID source : left()) {
      own.put(source, lane(source, bucket(perSecond), isDirect));
    }
    return opened;
  }

  private List<UUID> left() {
    try (DirectoryStream<Path> found = Files.newDirectoryStream(folder, Files::isDirectory)) {
      List<UUID> sources = new ArrayList<>();
      for (Path one : found) {
        sources.add(UUID.fromString(one.getFileName().toString()));
      }
      return sources;
    } catch (IOException unusable) {
      throw new UncheckedIOException("the spool folder " + folder + " cannot be read", unusable);
    }
  }

  boolean isWithinItsShare(SourceEvent event) {
    return quota(event).take();
  }

  private TokenBucket quota(SourceEvent event) {
    return quotas.computeIfAbsent(
        event.sourceId(),
        first -> bucket(event.channel() == SourceChannel.VES ? vesPerSecond : perSecond));
  }

  private static TokenBucket bucket(int perSecond) {
    return new TokenBucket(perSecond, SECONDS_OF_BURST * perSecond, System::nanoTime);
  }

  @Nullable Spool of(UUID source) {
    return own.get(source);
  }

  @Nullable Spool begin(SourceEvent event) {
    if (active() >= MOST_LANES) {
      return null;
    }
    UUID source = event.sourceId();
    Spool idle = own.get(source);
    if (idle != null) {
      return idle;
    }
    Spool begun = lane(source, quota(event), () -> false);
    own.put(source, begun);
    LOG.warn("source {} sends more than its share, its events wait on the disk", source);
    return begun;
  }

  private Spool lane(UUID source, TokenBucket quota, BooleanSupplier isItsTurn) {
    String name = source.toString();
    return new Spool(
        tools, name, folder.resolve(name), roomOfNoisySources, positionOf(name), quota, isItsTurn);
  }

  private SpoolPosition positionOf(String lane) {
    return positions.getOrDefault(lane, SpoolPosition.START);
  }

  @Override
  public Use use() {
    return new Use(room.used(), mostBytes, (int) active());
  }

  private long active() {
    return own.values().stream().filter(lane -> !lane.isIdle()).count();
  }

  void deleteWhatIsDone() throws InterruptedException {
    for (UUID source : List.copyOf(own.keySet())) {
      Spool lane = own.get(source);
      if (lane.isStoredToItsEnd()) {
        own.remove(source);
        lane.delete();
        positions.put(source.toString(), lane.position());
      }
    }
  }

  void close() throws InterruptedException {
    own.values().forEach(Spool::endSoon);
    for (Map.Entry<UUID, Spool> lane : own.entrySet()) {
      lane.getValue().close();
      positions.put(lane.getKey().toString(), lane.getValue().position());
    }
    own.clear();
    if (common != null) {
      common.close();
      positions.put(COMMON, common.position());
    }
  }
}

package dev.faultline.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.faultline.intake.NetSnmp.Informer;
import dev.faultline.platformtest.LocalService;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.env.ConfigurableEnvironment;
import tools.jackson.databind.JsonNode;

class RestartIT extends ListenerTest {

  private static final String DEVICE = "127.0.91.98";
  private static final Pattern NUMBER = Pattern.compile("\"text\":\"(\\d+)\"");
  private static final int USUAL = 2_000;

  private record Gap(Instant from, Instant to) {

    boolean covers(Instant sent) {
      return !sent.isBefore(from) && !sent.isAfter(to);
    }
  }

  @Autowired private ConfigurableEnvironment environment;

  @Autowired
  @Qualifier("platformDatabase")
  private DataSource platformLogin;

  private final Set<Integer> arrived = Collections.synchronizedSet(new LinkedHashSet<>());
  private IntakeProcess intake;
  private UUID tenant;
  private String host;
  private String source;

  @BeforeEach
  void registerTheDevice() throws Exception {
    tenant = operator(false);
    assertThat(setRanges(tenant, List.of("127.0.91.96/30")).status()).isEqualTo(200);
    host = "nr-" + UUID.randomUUID().toString().substring(0, 8);
    source = admin(tenant).made(Calls.SOURCES, syslog(host, host, DEVICE)).get("id").asString();
    records.watch(
        source,
        value -> {
          Matcher number = NUMBER.matcher(value);
          assertThat(number.find()).isTrue();
          arrived.add(Integer.valueOf(number.group(1)));
        });
    intake = new IntakeProcess(environment, platformLogin);
  }

  @AfterEach
  void bringEverythingBack() throws InterruptedException {
    LocalService.KAFKA.resume();
    intake.close();
    setRanges(tenant, List.of());
  }

  @Test
  void f10T03T12T14_whatAKillAHoldAndAStopCostLiesInTheirGaps() throws Exception {
    intake.start();
    Talker device = new Talker(DEVICE, intake.syslogPort, host, USUAL).start();

    TimeUnit.SECONDS.sleep(4);
    intake.kill();
    intake.start();
    TimeUnit.SECONDS.sleep(3);
    intake.hold();
    TimeUnit.SECONDS.sleep(6);
    intake.kill();
    intake.start();
    TimeUnit.SECONDS.sleep(3);
    Instant stopped = Instant.now();
    intake.endGracefully(Duration.ofSeconds(30));
    assertThat(intake.endedClean()).isTrue();
    Instant ended = Instant.now();
    intake.start();
    TimeUnit.SECONDS.sleep(2);
    List<Instant> sent = device.end();

    awaitTheLast(sent);
    everythingMissingLiesIn(gaps(3), sent);
    List<Integer> missedAtTheEnd =
        missing(sent).stream()
            .filter(n -> sent.get(n).isAfter(stopped) && sent.get(n).isBefore(ended))
            .toList();
    assertThat(missedAtTheEnd)
        .as("nothing is missing between the start of the stop and the close of the socket")
        .isEqualTo(
            IntStream.range(0, missedAtTheEnd.size())
                .mapToObj(i -> missedAtTheEnd.getFirst() + i)
                .toList());
    wholeMinutesBalance();
  }

  @Test
  void f10T03T11_nothingAnsweredIsLostWhenTheKillComesWhileSpooling() throws Exception {
    Calls admin = admin(tenant);
    String login = admin.made(Calls.PROFILES, profile("Core routers")).get("id").asString();
    JsonNode made = admin.made(Calls.SOURCES, inform("NR-AGG-03", login));
    String informing = made.get("id").asString();
    Informer informer = new Informer(made.get("informUser").asString());
    intake.start();
    Talker device = new Talker(DEVICE, intake.syslogPort, host, USUAL).start();
    TimeUnit.SECONDS.sleep(2);
    LocalService.KAFKA.pause();
    Map<Integer, CompletableFuture<Boolean>> informs = new TreeMap<>();
    try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < 12; i++) {
        int number = i;
        informs.put(
            number, CompletableFuture.supplyAsync(() -> isAnswered(informer, number), threads));
        TimeUnit.MILLISECONDS.sleep(600);
      }
      intake.kill();
      LocalService.KAFKA.resume();
      intake.start();
    }
    TimeUnit.SECONDS.sleep(2);
    List<Instant> sent = device.end();

    awaitTheLast(sent);
    everythingMissingLiesIn(gaps(1), sent);
    List<Integer> answered =
        informs.entrySet().stream()
            .filter(one -> one.getValue().join())
            .map(Map.Entry::getKey)
            .toList();
    assertThat(answered).hasSizeGreaterThan(5);
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() -> assertThat(informed(informing)).containsAll(answered));
    wholeMinutesBalance();
  }

  @Test
  void f10T03_aKillAfterAWriteWhileKafkaIsSilentStillShowsTheWholeGap() throws Exception {
    intake.start();
    Talker device = new Talker(DEVICE, intake.syslogPort, host, USUAL).start();
    intake.awaitWrite();
    TimeUnit.SECONDS.sleep(4);
    LocalService.KAFKA.pause();
    intake.awaitWrite();
    intake.kill();
    LocalService.KAFKA.resume();
    intake.start();
    TimeUnit.SECONDS.sleep(2);
    List<Instant> sent = device.end();

    awaitTheLast(sent);
    everythingMissingLiesIn(gaps(1), sent);
    Instant next = Instant.now().truncatedTo(ChronoUnit.MINUTES).plusSeconds(61);
    TimeUnit.MILLISECONDS.sleep(Duration.between(Instant.now(), next).toMillis());
    new Talker(DEVICE, intake.syslogPort, host, USUAL).talk(0, USUAL);
    intake.awaitWrite();
    wholeMinutesBalance();
    assertThat(minutes())
        .filteredOn(line -> !line.get("gap").asBoolean())
        .extracting(line -> line.get("received").asInt())
        .contains(USUAL);
  }

  @Test
  void f10T14_aReplayThatIsKilledTwiceBringsEachEventAndCountsItOnce() throws Exception {
    int sent = 134_000;
    intake.start();
    LocalService.KAFKA.pause();
    new Talker(DEVICE, intake.syslogPort, host, 5 * USUAL).talk(0, sent);
    intake.awaitWrite();
    intake.awaitWrite();
    int events = Math.toIntExact(sum("received"));
    assertThat(events + intake.droppedByTheKernel()).isEqualTo(sent);
    assertThat(events).isGreaterThan(sent / 2);
    LocalService.KAFKA.resume();

    for (int part = 1; part <= 2; part++) {
      int enough = part * events / 4;
      await()
          .atMost(Duration.ofSeconds(30))
          .pollInterval(Duration.ofMillis(2))
          .until(() -> arrived.size() > enough);
      intake.kill();
      TimeUnit.SECONDS.sleep(1);
      assertThat(arrived).as("the kill came in the middle").hasSizeLessThan(events);
      intake.start();
    }

    await().atMost(Duration.ofSeconds(60)).until(() -> arrived.size() == events);
    await().atMost(Duration.ofSeconds(25)).untilAsserted(() -> assertThat(sum("spooled")).isZero());
    assertThat(sum("received")).isEqualTo(events);
    assertThat(sum("published") + sum("folded")).isEqualTo(events);
    assertThat(sum("dropped")).isZero();
  }

  private boolean isAnswered(Informer informer, int number) {
    try {
      return informer.isAnswered(intake.trapPort, 40, 1, number);
    } catch (Exception broken) {
      throw new IllegalStateException(broken);
    }
  }

  private List<Integer> informed(String informing) {
    return records.of(informing).stream()
        .map(one -> Calls.JSON.readTree(one.value()).get("snmp").get("varbinds").get(0))
        .map(value -> Integer.valueOf(value.get("value").asString()))
        .toList();
  }

  private void awaitTheLast(List<Instant> sent) {
    await().atMost(Duration.ofSeconds(60)).until(() -> arrived.contains(sent.size() - 1));
  }

  private List<Integer> missing(List<Instant> sent) {
    return IntStream.range(0, sent.size()).filter(n -> !arrived.contains(n)).boxed().toList();
  }

  private void everythingMissingLiesIn(List<Gap> gaps, List<Instant> sent) {
    List<Integer> missing = missing(sent);
    assertThat(missing).isNotEmpty();
    assertThat(missing)
        .filteredOn(n -> gaps.stream().noneMatch(gap -> gap.covers(sent.get(n))))
        .as("missing outside of " + gaps)
        .isEmpty();
    assertThat(new ArrayList<>(arrived)).isSorted();
  }

  private List<Gap> gaps(int expected) {
    List<Gap> gaps =
        admin(tenant)
            .get("/api/intake/v1/losses?from=%s&to=%s".formatted(from(), to()))
            .body()
            .valueStream()
            .filter(one -> one.get("reason").asString().equals("RESTART_GAP"))
            .map(
                one ->
                    new Gap(
                        Instant.parse(one.get("from").asString()),
                        Instant.parse(one.get("to").asString())))
            .toList();
    assertThat(gaps).hasSize(expected);
    return gaps;
  }

  private void wholeMinutesBalance() {
    intake.awaitWrite();
    assertThat(minutes())
        .filteredOn(line -> !line.get("gap").asBoolean())
        .allSatisfy(
            line ->
                assertThat(line.get("received").asLong())
                    .isEqualTo(
                        List.of("published", "folded", "spooled", "rejected", "dropped").stream()
                            .mapToLong(bucket -> line.get(bucket).asLong())
                            .sum()));
  }

  private long sum(String bucket) {
    return minutes().stream().mapToLong(line -> line.get(bucket).asLong()).sum();
  }

  private List<JsonNode> minutes() {
    return admin(tenant)
        .get("/api/intake/v1/accounting?from=%s&to=%s&sourceId=%s".formatted(from(), to(), source))
        .body()
        .valueStream()
        .toList();
  }

  private static Instant from() {
    return Instant.now().truncatedTo(ChronoUnit.MINUTES).minusSeconds(600);
  }

  private static Instant to() {
    return Instant.now().truncatedTo(ChronoUnit.MINUTES).plusSeconds(120);
  }
}

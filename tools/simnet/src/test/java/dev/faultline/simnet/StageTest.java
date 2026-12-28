package dev.faultline.simnet;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import javax.net.ssl.SSLContext;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.snmp4j.CommandResponder;
import org.snmp4j.CommandResponderEvent;
import org.snmp4j.MessageDispatcherImpl;
import org.snmp4j.PDU;
import org.snmp4j.mp.SnmpConstants;
import org.snmp4j.mp.StatusInformation;
import org.snmp4j.security.SecurityProtocols;
import org.snmp4j.security.USM;
import org.snmp4j.smi.Address;
import org.snmp4j.smi.OID;
import org.snmp4j.smi.OctetString;
import org.snmp4j.smi.UdpAddress;
import org.snmp4j.smi.VariableBinding;
import org.snmp4j.transport.DefaultUdpTransportMapping;
import org.w3c.dom.Document;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class StageTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String TOKEN = UUID.randomUUID().toString();
  private static final String AGENT = "NR-ACC-012";
  private static final String FAST = "?speed=1000";

  private record Trap(int type, String engine, OID name, List<VariableBinding> fields) {

    private String field(int number) {
      return fields.stream()
          .filter(field -> field.getOid().equals(new OID(Notices.PRIVATE + "10." + number)))
          .map(field -> field.getVariable().toString())
          .findFirst()
          .orElseThrow();
    }

    private long ticks() {
      return fields.getFirst().getVariable().toLong();
    }
  }

  @TempDir private static Path files;

  private static final List<Trap> TRAPS = new CopyOnWriteArrayList<>();
  private static final HttpClient HTTP = HttpClient.newHttpClient();

  private static DefaultUdpTransportMapping receiver;
  private static DatagramSocket syslog;
  private static Operator operator;
  private static Stage stage;
  private static Control control;
  private static int collector;

  @BeforeAll
  static void start() throws Exception {
    Networks.made(files, Networks.SEED);
    NetworkModel whole = NetworkModel.read(files, "veldmark");
    Element known =
        whole.agents().stream().filter(one -> one.name().equals(AGENT)).findFirst().orElseThrow();
    NetworkModel network =
        new NetworkModel(
            List.of(known.copy(AGENT, Networks.freePort())), whole.senders(), whole.names());
    SnmpUser traps =
        new SnmpUser(Simnet.TRAPS, UUID.randomUUID().toString(), UUID.randomUUID().toString());
    SnmpUser poller =
        new SnmpUser(Simnet.POLLER, UUID.randomUUID().toString(), UUID.randomUUID().toString());
    int port = Networks.freePort();
    receive(port, traps, whole);
    InetAddress here = InetAddress.getByName("127.0.0.1");
    syslog = new DatagramSocket(new InetSocketAddress(here, 0));
    syslog.setSoTimeout(5_000);
    collector = Networks.freePort();
    Targets targets =
        Targets.of(
            "127.0.0.1", port, syslog.getLocalPort(), "http://127.0.0.1:" + collector + "/events");
    operator =
        new Operator(
            here,
            network,
            new Operator.Users(poller, traps),
            targets,
            Files.createDirectories(files.resolve("inbox")),
            Clock.systemUTC(),
            SSLContext.getDefault());
    stage =
        new Stage(
            List.of(operator), Path.of("scenarios"), files.resolve("truth"), Clock.systemUTC());
    control =
        new Control(new InetSocketAddress(here, 0), stage, TOKEN, files.resolve("veldmark.csv"));
  }

  private static void receive(int port, SnmpUser user, NetworkModel network) throws IOException {
    USM users =
        new USM(
            SecurityProtocols.getInstance().addDefaultProtocols(),
            new OctetString(EngineIds.of("receiver")),
            1);
    users.addUser(user.keys());
    for (String name :
        List.of(
            "NR-CORE-01",
            "NR-AGG-03",
            "NR-GNB-031",
            "NR-GNB-032",
            "NR-GNB-033",
            "NR-GNB-034",
            "NR-GNB-035",
            "NR-GNB-036",
            "NR-ACC-014",
            AGENT)) {
      assertThat(network.senders()).contains(name);
      users.addUser(user.keys(), new OctetString(EngineIds.of(name)));
    }
    MessageDispatcherImpl dispatcher = Device.dispatcher(users);
    dispatcher.addCommandResponder(new Receiver());
    receiver = new DefaultUdpTransportMapping(new UdpAddress("127.0.0.1/" + port));
    receiver.addTransportListener(dispatcher);
    dispatcher.addTransportMapping(receiver);
    receiver.listen();
  }

  private static final class Receiver implements CommandResponder {
    @Override
    public <A extends Address> void processPdu(CommandResponderEvent<A> event) {
      PDU pdu = event.getPDU();
      List<VariableBinding> fields = List.copyOf(pdu.getVariableBindings());
      TRAPS.add(
          new Trap(
              pdu.getType(),
              ((org.snmp4j.ScopedPDU) pdu).getContextEngineID().toHexString(),
              (OID) fields.get(1).getVariable(),
              fields));
      event.setProcessed(true);
      if (pdu.getType() == PDU.INFORM) {
        PDU answer = (PDU) pdu.clone();
        answer.setType(PDU.RESPONSE);
        try {
          event
              .getMessageDispatcher()
              .returnResponsePdu(
                  event.getMessageProcessingModel(),
                  event.getSecurityModel(),
                  event.getSecurityName(),
                  event.getSecurityLevel(),
                  answer,
                  event.getMaxSizeResponsePDU(),
                  event.getStateReference(),
                  new StatusInformation());
        } catch (IOException refused) {
          throw new IllegalStateException(refused);
        }
      }
    }
  }

  @AfterAll
  static void stop() throws IOException {
    control.close();
    stage.close();
    receiver.close();
    syslog.close();
  }

  @BeforeEach
  void reset() throws Exception {
    assertThat(ask("POST", "/reset", "").statusCode()).isEqualTo(204);
    TRAPS.clear();
  }

  @Test
  void f07T04_fibreCutSendsNineRaisesAndNineClearsAndTheTruthNamesTheFibre() throws Exception {
    String run = start("fibre-cut-nr12" + "/runs" + FAST);

    until(() -> TRAPS.size() == 18);
    waitFor(run, "DONE");

    assertThat(TRAPS.stream().filter(trap -> trap.name().equals(new OID(Notices.PRIVATE + 1))))
        .hasSize(9)
        .first()
        .satisfies(
            trap -> {
              assertThat(trap.type()).isEqualTo(PDU.TRAP);
              assertThat(trap.engine())
                  .isEqualTo(new OctetString(EngineIds.of("NR-CORE-01")).toHexString());
              assertThat(trap.field(1)).isEqualTo("lossOfSignal");
              assertThat(trap.field(2)).isEqualTo("critical");
              assertThat(trap.field(3)).isEqualTo("NR-CORE-01/if7");
              assertThat(trap.field(4)).isEqualTo("No light on port 7");
            });
    assertThat(TRAPS.stream().filter(trap -> trap.name().equals(new OID(Notices.PRIVATE + 2))))
        .hasSize(9)
        .allSatisfy(trap -> assertThat(trap.field(2)).isEqualTo("cleared"));
    JsonNode truth = JSON.readTree(ask("GET", "/runs/" + run + "/truth", "").body());
    assertThat(truth.get("scenarioRun").asString()).isEqualTo(run);
    assertThat(truth.get("rootResource").asString()).isEqualTo("NR-FIB-12");
    assertThat(truth.get("members")).hasSize(9);
    assertThat(truth.get("notMembers").get(0).asString()).isEqualTo("NR-GNB-037");
    assertThat(JSON.readTree(ask("GET", "/counters", "").body()))
        .hasSize(2)
        .allSatisfy(
            line -> {
              assertThat(line.get("scenario").asString()).isEqualTo("fibre-cut-nr12");
              assertThat(line.get("channel").asString()).isEqualTo("SNMP_TRAP");
              assertThat(line.get("sent").asInt()).isEqualTo(9);
            });
  }

  @Test
  void truthStandsBeforeTheFirstPacket() throws Exception {
    String run = byHand("{at: 1h, element: NR-ACC-012, emit: coldStart}");

    assertThat(files.resolve("truth/" + run + ".jsonl")).exists();
    assertThat(TRAPS).isEmpty();
    assertThat(ask("DELETE", "/runs/" + run, "").statusCode()).isEqualTo(204);
    waitFor(run, "STOPPED");
    assertThat(TRAPS).isEmpty();
  }

  @Test
  void twoStoriesOnOneElementBothPlayToTheirEnd() throws Exception {
    String one = start("fibre-cut-nr12/runs" + FAST);
    String two = start("fibre-cut-nr12/runs" + FAST);

    waitFor(one, "DONE");
    waitFor(two, "DONE");

    until(() -> TRAPS.size() == 36);
  }

  @Test
  void clockThatIsThreeDaysAheadShowsInTheMessage() throws Exception {
    Instant before = Instant.now().plus(Duration.ofDays(3)).minusSeconds(1);
    waitFor(
        byHand(
            "{at: 0s, element: NR-ACC-012, emit: syslog, code: LINK, severity: critical,"
                + " text: link flap, clockOffset: 3d}"),
        "DONE");
    String line = received();

    assertThat(line).startsWith("<186>1 ").endsWith(" NR-ACC-012 simnet - LINK - link flap");
    assertThat(Instant.parse(line.split(" ")[1])).isBetween(before, before.plusSeconds(30));
  }

  @Test
  void lateRaiseCarriesTheTimeOfItsBirth() throws Exception {
    waitFor(start("clear-first/runs?speed=20"), "DONE");
    until(() -> TRAPS.size() == 2);

    assertThat(TRAPS)
        .extracting(Trap::name)
        .containsExactly(SnmpConstants.linkUp, SnmpConstants.linkDown);
    assertThat(TRAPS.getLast().ticks()).isLessThan(TRAPS.getFirst().ticks());
  }

  @Test
  void elementWithInformsLearnsTheReceiverAndGetsItsAnswer() throws Exception {
    waitFor(
        byHand("{at: 0s, element: NR-ACC-001, emit: raise, code: unavailable, text: gone}"),
        "DONE");
    until(() -> !TRAPS.isEmpty());

    assertThat(TRAPS.getFirst().type()).isEqualTo(PDU.INFORM);
    assertThat(JSON.readTree(ask("GET", "/counters", "").body()).get(0).get("channel").asString())
        .isEqualTo("SNMP_INFORM");
  }

  @Test
  void mutedElementSendsNothingButItsFaultEndsAllTheSame() throws Exception {
    String alarms = "1.3.6.1.2.1.118.1.2.2.1";
    DeviceTables tables = operator.agent(AGENT).tables();
    waitFor(byHand("{at: 0s, element: NR-ACC-012, emit: linkDown, port: 2}"), "DONE");
    until(() -> TRAPS.size() == 1);
    VariableBinding first = tables.after(new OID(alarms));
    assertThat(first.getOid().startsWith(new OID(alarms + ".4.0.8"))).isTrue();
    assertThat(tables.at(new OID("1.3.6.1.2.1.2.2.1.8.2")).toValueString()).isEqualTo("2");
    assertThat(count(tables, alarms + ".9")).isEqualTo(1);
    assertThat(count(tables, "1.3.6.1.2.1.118.1.2.3.1.2")).isEqualTo(4);

    assertThat(ask("POST", "/elements/NR-ACC-012/mute", "").statusCode()).isEqualTo(204);
    waitFor(byHand("{at: 0s, element: NR-ACC-012, emit: linkUp, port: 2}"), "DONE");

    assertThat(count(tables, "1.3.6.1.2.1.118")).isZero();
    assertThat(tables.at(new OID("1.3.6.1.2.1.2.2.1.8.2")).toValueString()).isEqualTo("1");
    assertThat(TRAPS).hasSize(1);
    assertThat(ask("DELETE", "/elements/NR-ACC-012/mute", "").statusCode()).isEqualTo(204);
    waitFor(byHand("{at: 0s, element: NR-ACC-012, emit: linkUp, port: 2}"), "DONE");
    until(() -> TRAPS.size() == 2);
  }

  @Test
  void stepOnAPortThatDoesNotExistFailsTheRun() throws Exception {
    waitFor(byHand("{at: 0s, element: NR-ACC-012, emit: linkDown, port: 99}"), "FAILED");
    assertThat(TRAPS).isEmpty();
  }

  @Test
  void loadAndCounterStepsChangeTheFlow() throws Exception {
    DeviceTables tables = operator.agent(AGENT).tables();
    OID octets = new OID("1.3.6.1.2.1.2.2.1.10.1");
    waitFor(byHand("{at: 0s, element: NR-ACC-012, emit: counterWrap, port: 1}"), "DONE");
    long before = tables.at(octets).getVariable().toLong();
    waitFor(byHand("{at: 0s, element: NR-ACC-012, emit: counterReset, port: 1}"), "DONE");

    assertThat(before).isPositive();
    assertThat(tables.at(octets).getVariable().toLong()).isLessThan(100_000_000);
  }

  @Test
  void restartedDeviceCountsFromZero() throws Exception {
    DeviceTables tables = operator.agent(AGENT).tables();
    OID octets = new OID("1.3.6.1.2.1.31.1.1.1.6.1");
    long before = tables.at(octets).getVariable().toLong();
    waitFor(byHand("{at: 0s, element: NR-ACC-012, emit: coldStart}"), "DONE");

    assertThat(tables.at(octets).getVariable().toLong()).isLessThan(before / 100);
    assertThat(tables.at(new OID("1.3.6.1.2.1.1.3.0")).getVariable().toLong()).isLessThan(1_000);
  }

  @Test
  void performanceFilesFollowEachOtherAndOneComesCorrected() throws Exception {
    waitFor(start("pm-normal/runs" + FAST), "DONE");
    List<String> names;
    try (Stream<Path> found = Files.list(files.resolve("inbox/NR-GNB-031"))) {
      names = found.map(file -> file.getFileName().toString()).sorted().toList();
    }
    Document file =
        DocumentBuilderFactory.newDefaultNSInstance()
            .newDocumentBuilder()
            .parse(files.resolve("inbox/NR-GNB-031/" + names.getFirst()).toFile());

    assertThat(names)
        .hasSize(4)
        .allMatch(
            name ->
                name.matches(
                    "A\\d{8}\\.\\d\\d(00|15|30|45)\\+0000-\\d{4}\\+0000_NR-GNB-031\\.xml"));
    assertThat(file.getElementsByTagNameNS("*", "measValue").getLength()).isEqualTo(3);
    assertThat(file.getElementsByTagNameNS("*", "r").getLength()).isEqualTo(12);

    waitFor(start("pm-corrected/runs" + FAST), "DONE");
    try (Stream<Path> found = Files.list(files.resolve("inbox/NR-GNB-031"))) {
      assertThat(found.filter(one -> one.toString().endsWith("_-_2.xml"))).hasSize(1);
    }
  }

  @Test
  void eventForTheCollectorIsCountedEvenWhenNobodyListens() throws Exception {
    waitFor(
        byHand("{at: 0s, element: NR-GNB-031, emit: ves, code: cellDown, clearAfter: 1s}"), "DONE");

    JsonNode counted = JSON.readTree(ask("GET", "/counters", "").body());
    assertThat(counted.get(0).get("channel").asString()).isEqualTo("VES");
    assertThat(counted.get(0).get("sent").asInt()).isEqualTo(2);
  }

  @Test
  void eventCarriesTheLoginThatItsElementWasGiven() throws Exception {
    LinkedBlockingQueue<List<String>> logins = new LinkedBlockingQueue<>();
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", collector), 0);
    server.createContext(
        "/events",
        exchange -> {
          logins.add(exchange.getRequestHeaders().getOrDefault("Authorization", List.of()));
          exchange.sendResponseHeaders(202, -1);
          exchange.close();
        });
    server.start();
    try {
      String event = "{at: 0s, element: %s, emit: ves, code: cellDown}";
      String path = "/elements/NR-GNB-031/ves-login";
      assertThat(ask("PUT", path, "{\"user\":\"gnb\",\"password\":\"invented\"}").statusCode())
          .isEqualTo(204);
      waitFor(byHand(event.formatted("NR-GNB-031")), "DONE");
      assertThat(logins.poll(5, TimeUnit.SECONDS)).containsExactly("Basic Z25iOmludmVudGVk");
      waitFor(byHand(event.formatted("NR-GNB-032")), "DONE");
      assertThat(logins.poll(5, TimeUnit.SECONDS)).isEmpty();
    } finally {
      server.stop(0);
    }
    assertThat(ask("PUT", "/elements/none/ves-login", "{}").statusCode()).isEqualTo(404);
    assertThat(ask("PUT", "/elements/NR-GNB-031/ves-login", "{}").statusCode()).isEqualTo(400);
  }

  @Test
  void requestThatIsWrongIsRefusedWithItsReason() throws Exception {
    HttpResponse<String> open =
        HTTP.send(HttpRequest.newBuilder(address("/counters")).build(), BodyHandlers.ofString());
    assertThat(open.statusCode()).isEqualTo(401);
    assertThat(ask("POST", "/scenarios/no-such/runs", "").statusCode()).isEqualTo(404);
    assertThat(ask("POST", "/scenarios/drift/runs", "").statusCode()).isEqualTo(404);
    assertThat(ask("POST", "/scenarios/..%2Fpom/runs", "").statusCode()).isEqualTo(404);
    assertThat(ask("POST", "/scenarios/power-site/runs?speed=0", "").statusCode()).isEqualTo(400);
    assertThat(ask("POST", "/scenarios/power-site/runs?speed=NaN", "").statusCode()).isEqualTo(400);
    assertThat(ask("POST", "/steps", "{").statusCode()).isEqualTo(400);
    assertThat(ask("POST", "/steps", "").statusCode()).isEqualTo(400);
    assertThat(
            ask("POST", "/steps", "{at: soon, element: NR-ACC-012, emit: coldStart}").statusCode())
        .isEqualTo(400);
    assertThat(ask("GET", "/runs/none", "").statusCode()).isEqualTo(404);
    assertThat(ask("POST", "/elements/none/mute", "").statusCode()).isEqualTo(404);
    assertThat(ask("GET", "/model.csv", "").body()).contains("NR-AGG-03");
    assertThat(
            HTTP.send(HttpRequest.newBuilder(address("/health")).build(), BodyHandlers.ofString())
                .statusCode())
        .isEqualTo(200);
  }

  private static int count(DeviceTables tables, String below) {
    OID branch = new OID(below);
    int found = 0;
    VariableBinding next = tables.after(branch);
    while (next.getOid().startsWith(branch) && !next.isException()) {
      found++;
      next = tables.after(next.getOid());
    }
    return found;
  }

  private static String received() throws IOException {
    DatagramPacket packet = new DatagramPacket(new byte[2_048], 2_048);
    syslog.receive(packet);
    return new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8);
  }

  private static String start(String path) throws Exception {
    return started(ask("POST", "/scenarios/" + path, ""));
  }

  private static String byHand(String step) throws Exception {
    return started(ask("POST", "/steps", step));
  }

  private static String started(HttpResponse<String> answer) {
    assertThat(answer.statusCode()).as(answer.body()).isEqualTo(202);
    return JSON.readTree(answer.body()).get("runId").asString();
  }

  private static void waitFor(String run, String state) throws Exception {
    until(() -> stage.run(run).view().state() != Run.State.RUNNING);
    JsonNode view = JSON.readTree(ask("GET", "/runs/" + run, "").body());
    assertThat(view.get("state").asString()).isEqualTo(state);
    assertThat(view.get("failed").asInt()).isZero();
  }

  private static void until(BooleanSupplier done) throws InterruptedException {
    Instant end = Instant.now().plusSeconds(20);
    while (!done.getAsBoolean()) {
      assertThat(Instant.now()).as("traps so far: %s", TRAPS.size()).isBefore(end);
      Thread.sleep(20);
    }
  }

  private static HttpResponse<String> ask(String method, String path, String body)
      throws IOException, InterruptedException {
    return HTTP.send(
        HttpRequest.newBuilder(address(path))
            .header(Control.TOKEN, TOKEN)
            .method(method, BodyPublishers.ofString(body))
            .build(),
        BodyHandlers.ofString());
  }

  private static URI address(String path) {
    return URI.create("http://127.0.0.1:" + control.port() + path);
  }
}

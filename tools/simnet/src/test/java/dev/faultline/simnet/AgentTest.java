package dev.faultline.simnet;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.simnet.Agent.Poller;
import dev.faultline.simnet.Element.Neighbour;
import java.io.IOException;
import java.net.DatagramSocket;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.snmp4j.MessageDispatcherImpl;
import org.snmp4j.PDU;
import org.snmp4j.ScopedPDU;
import org.snmp4j.Snmp;
import org.snmp4j.UserTarget;
import org.snmp4j.mp.MPv3;
import org.snmp4j.mp.SnmpConstants;
import org.snmp4j.security.AuthHMAC192SHA256;
import org.snmp4j.security.PrivAES128;
import org.snmp4j.security.SecurityLevel;
import org.snmp4j.security.SecurityProtocols;
import org.snmp4j.security.USM;
import org.snmp4j.security.UsmUser;
import org.snmp4j.smi.Integer32;
import org.snmp4j.smi.Null;
import org.snmp4j.smi.OID;
import org.snmp4j.smi.OctetString;
import org.snmp4j.smi.UdpAddress;
import org.snmp4j.smi.Variable;
import org.snmp4j.smi.VariableBinding;
import org.snmp4j.transport.DefaultUdpTransportMapping;

class AgentTest {

  private static final int LARGEST_MESSAGE = 65_507;
  private static final Instant NOW = Instant.parse("2027-01-05T10:00:00Z");
  private static final String SYSTEM_NAME = "1.3.6.1.2.1.1.5.0";
  private static final String OCTETS_IN = "1.3.6.1.2.1.31.1.1.1.6.1";
  private static final String LAST = "1.3.6.1.2.1.47.1.1.1.1.13.1";

  private final Poller poller =
      new Poller(Simnet.POLLER, UUID.randomUUID().toString(), UUID.randomUUID().toString());
  private final Element element =
      new Element(
          "NR-ACC-900",
          "NR-S900",
          "Kvitholm Networks",
          "KN-1200",
          "ACC-900",
          freePort(),
          List.of(
              Port.of(Role.ACCESS_ROUTER, "ACC-900", 1), Port.of(Role.ACCESS_ROUTER, "ACC-900", 2)),
          Map.of(1, new Neighbour("NR-AGG-01", 3)));

  private Agent agent;
  private Snmp client;

  @BeforeEach
  void start() throws IOException {
    agent = agentAt(NOW);
    client = client(LARGEST_MESSAGE);
  }

  @AfterEach
  void stop() throws IOException {
    client.close();
    agent.close();
  }

  @Test
  void valueThatExistsIsAnsweredAndAnotherIsNamedMissing() throws IOException {
    PDU answer = ask(PDU.GET, SYSTEM_NAME, "1.3.6.1.2.1.1.99.0");

    assertThat(answer.getErrorStatus()).isZero();
    assertThat(value(answer, 0)).hasToString("NR-ACC-900");
    assertThat(value(answer, 1)).isEqualTo(Null.noSuchInstance);
  }

  @Test
  void neighbourIsNamedOnThePortThatLeadsToIt() throws IOException {
    PDU answer = ask(PDU.GET, "1.0.8802.1.1.2.1.4.1.1.9.0.1.1", "1.0.8802.1.1.2.1.4.1.1.7.0.1.1");

    assertThat(value(answer, 0)).hasToString("NR-AGG-01");
    assertThat(value(answer, 1)).hasToString("if3");
  }

  @Test
  void countersFollowTheClockAndNotTheStart() throws IOException {
    long before = value(ask(PDU.GET, OCTETS_IN), 0).toLong();
    agent.close();
    agent = agentAt(NOW.plus(Duration.ofSeconds(60)));
    client.close();
    client = client(LARGEST_MESSAGE);
    long after = value(ask(PDU.GET, OCTETS_IN), 0).toLong();

    assertThat(after - before).isEqualTo(60 * element.ports().getFirst().inPerSecond());
  }

  @Test
  void walkEndsAfterTheLastValue() throws IOException {
    assertThat(value(ask(PDU.GETNEXT, LAST), 0)).isEqualTo(Null.endOfMibView);

    PDU rows = ask(PDU.GETBULK, LAST);

    assertThat(rows.size()).isEqualTo(1);
    assertThat(value(rows, 0)).isEqualTo(Null.endOfMibView);
  }

  @Test
  void bulkAnswerIsCutToTheSizeTheClientAllows() throws IOException {
    PDU whole = ask(PDU.GETBULK, "1.3");
    client.close();
    client = client(700);
    PDU cut = ask(PDU.GETBULK, "1.3");

    assertThat(whole.size()).isEqualTo(50);
    assertThat(cut.getErrorStatus()).isZero();
    assertThat(cut.size()).isBetween(1, 49);
  }

  @Test
  void nothingIsWrittenAndNothingIsToldWithoutEncryption() throws IOException {
    assertThat(ask(PDU.SET, SYSTEM_NAME).getErrorStatus()).isEqualTo(PDU.notWritable);

    PDU open = ask(target(SecurityLevel.AUTH_NOPRIV), PDU.GET, SYSTEM_NAME);

    assertThat(open.getErrorStatus()).isEqualTo(PDU.authorizationError);
    assertThat(value(open, 0)).isNotEqualTo(new OctetString("NR-ACC-900"));
  }

  private Agent agentAt(Instant time) throws IOException {
    return new Agent(
        element,
        new UdpAddress("127.0.0.1/" + element.agentPort()),
        poller,
        Clock.fixed(time, ZoneOffset.UTC));
  }

  private Snmp client(int largestMessage) throws IOException {
    USM users =
        new USM(
            SecurityProtocols.getInstance().addDefaultProtocols(),
            new OctetString(MPv3.createLocalEngineID()),
            1);
    users.addUser(
        new UsmUser(
            new OctetString(poller.user()),
            AuthHMAC192SHA256.ID,
            new OctetString(poller.authentication()),
            PrivAES128.ID,
            new OctetString(poller.privacy())));
    MessageDispatcherImpl dispatcher = new MessageDispatcherImpl();
    dispatcher.addMessageProcessingModel(new MPv3(users));
    DefaultUdpTransportMapping transport =
        new DefaultUdpTransportMapping(new UdpAddress("127.0.0.1/0"));
    transport.setMaxInboundMessageSize(largestMessage);
    Snmp made = new Snmp(dispatcher, transport);
    made.listen();
    return made;
  }

  private UserTarget<UdpAddress> target(int level) {
    UserTarget<UdpAddress> target =
        new UserTarget<>(
            new UdpAddress("127.0.0.1/" + element.agentPort()),
            new OctetString(poller.user()),
            element.engineId(),
            level);
    target.setVersion(SnmpConstants.version3);
    target.setTimeout(5_000);
    return target;
  }

  private PDU ask(int type, String... names) throws IOException {
    return ask(target(SecurityLevel.AUTH_PRIV), type, names);
  }

  private PDU ask(UserTarget<UdpAddress> target, int type, String... names) throws IOException {
    ScopedPDU question = new ScopedPDU();
    question.setType(type);
    for (String name : names) {
      question.add(new VariableBinding(new OID(name), new Integer32(1)));
    }
    if (type == PDU.GETBULK) {
      question.setMaxRepetitions(50);
    }
    PDU answer = client.send(question, target).getResponse();
    assertThat(answer).as("answer of the agent").isNotNull();
    return answer;
  }

  private static Variable value(PDU answer, int place) {
    return answer.get(place).getVariable();
  }

  private static int freePort() {
    while (true) {
      int port = ThreadLocalRandom.current().nextInt(22_000, 32_000);
      try (DatagramSocket taken = new DatagramSocket(port)) {
        return taken.getLocalPort();
      } catch (IOException inUse) {
        Thread.onSpinWait();
      }
    }
  }
}

package dev.faultline.simnet;

import dev.faultline.simnet.ActiveAlarms.Alarm;
import dev.faultline.simnet.Plan.Event;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.net.ssl.SSLContext;
import org.snmp4j.MessageDispatcherImpl;
import org.snmp4j.PDU;
import org.snmp4j.Snmp;
import org.snmp4j.UserTarget;
import org.snmp4j.event.ResponseEvent;
import org.snmp4j.event.ResponseListener;
import org.snmp4j.mp.SnmpConstants;
import org.snmp4j.security.SecurityLevel;
import org.snmp4j.security.USM;
import org.snmp4j.smi.Address;
import org.snmp4j.smi.OID;
import org.snmp4j.smi.OctetString;
import org.snmp4j.smi.UdpAddress;
import org.snmp4j.smi.VariableBinding;
import org.snmp4j.transport.DefaultUdpTransportMapping;

final class Operator implements AutoCloseable {

  record Users(SnmpUser poller, SnmpUser traps) {}

  record Moment(Instant begin, Instant now, Instant periodEnd) {}

  record Message(Channel channel, Sending sending) {}

  @FunctionalInterface
  interface Sending {
    void send() throws IOException;
  }

  private static final Set<String> SEND_INFORMS =
      Set.of("NR-ACC-001", "EH-ACC-001", "SM-ACC-001", "WM-ACC-001");
  private static final int REPEAT_AFTER_MILLIS = 5_000;
  private static final int REPEATS = 3;

  private final InetAddress address;
  private final NetworkModel network;
  private final Users users;
  private final Targets targets;
  private final Path inbox;
  private final Clock clock;
  private final Map<String, Device> devices = new ConcurrentHashMap<>();
  private final Map<String, Agent> agents = new HashMap<>();
  private final Map<String, Snmp> informers = new ConcurrentHashMap<>();
  private final DefaultUdpTransportMapping traps;
  private final DatagramSocket syslog;
  private final HttpClient ves;
  private final Map<String, String> vesLogins = new ConcurrentHashMap<>();

  Operator(
      InetAddress address,
      NetworkModel network,
      Users users,
      Targets targets,
      Path inbox,
      Clock clock,
      SSLContext trust)
      throws IOException {
    this.address = address;
    this.network = network;
    this.users = users;
    this.targets = targets;
    this.inbox = inbox;
    this.clock = clock;
    traps = new DefaultUdpTransportMapping(new UdpAddress(address, 0));
    syslog = new DatagramSocket(new InetSocketAddress(address, 0));
    ves =
        HttpClient.newBuilder()
            .localAddress(address)
            .connectTimeout(Duration.ofSeconds(5))
            .version(HttpClient.Version.HTTP_1_1)
            .sslContext(trust)
            .build();
    for (Element element : network.agents()) {
      Device device =
          new Device(element.name(), element.serial(), clock, users.poller(), users.traps());
      devices.put(element.name(), device);
      agents.put(
          element.name(), new Agent(element, device, new UdpAddress(address, element.agentPort())));
    }
  }

  NetworkModel network() {
    return network;
  }

  boolean has(String element) {
    return network.senders().contains(element);
  }

  Device device(String element) {
    return devices.computeIfAbsent(
        element, name -> new Device(name, name, clock, users.poller(), users.traps()));
  }

  void giveVesLogin(String element, String user, String password) {
    byte[] login = (user + ":" + password).getBytes(StandardCharsets.UTF_8);
    vesLogins.put(element, "Basic " + Base64.getEncoder().encodeToString(login));
  }

  Agent agent(String element) {
    return agents.get(element);
  }

  void renew() {
    devices.values().forEach(Device::renew);
    agents.values().forEach(Agent::renew);
  }

  Optional<Message> happen(Event event, Moment moment) {
    Device device = device(event.element());
    Optional<DeviceTables> tables =
        Optional.ofNullable(agents.get(event.element())).map(Agent::tables);
    return switch (event.kind()) {
      case MUTE, UNMUTE -> {
        device.mute(event.kind() == Kind.MUTE);
        yield Optional.empty();
      }
      case LOAD -> {
        tables.ifPresent(known -> known.load(event.port(), event.percent()));
        yield Optional.empty();
      }
      case COUNTER_WRAP -> {
        tables.ifPresent(known -> known.endWithinFiveMinutes(event.port()));
        yield Optional.empty();
      }
      case COUNTER_RESET -> {
        tables.ifPresent(known -> known.reset(event.port()));
        yield Optional.empty();
      }
      case RAISE, CLEAR, COLD_START, LINK_DOWN, LINK_UP ->
          Optional.of(trap(event, moment, device, tables));
      case SYSLOG -> {
        byte[] line = Messages.syslog(event, moment.now()).getBytes(StandardCharsets.UTF_8);
        yield Optional.of(
            new Message(
                Channel.SYSLOG_UDP,
                () -> syslog.send(new DatagramPacket(line, line.length, targets.syslog()))));
      }
      case VES -> {
        String body = Messages.ves(event, moment.begin(), moment.now());
        yield Optional.of(new Message(Channel.VES, () -> post(event.element(), body)));
      }
      case PM_FILE -> {
        Messages.File file = Messages.performance(event, moment.periodEnd());
        yield Optional.of(new Message(Channel.PM_FILE, () -> write(event.element(), file)));
      }
    };
  }

  private Message trap(Event event, Moment moment, Device device, Optional<DeviceTables> tables) {
    OID name = Notices.name(event.kind());
    List<VariableBinding> fields = Notices.fields(event, moment.begin());
    boolean isInform = SEND_INFORMS.contains(event.element());
    if (event.kind() == Kind.COLD_START) {
      device.restart();
    }
    tables.ifPresent(
        known ->
            known.happen(
                event, new Alarm(name, fields, Notices.dateAndTime(moment.now()), text(event))));
    PDU pdu = Notices.pdu(isInform ? PDU.INFORM : PDU.TRAP, device, name, fields);
    return isInform
        ? new Message(Channel.SNMP_INFORM, () -> inform(device, pdu))
        : new Message(
            Channel.SNMP_TRAP,
            () -> device.dispatcher().sendPdu(traps, target(device), pdu, false));
  }

  private static String text(Event event) {
    return event.text().isEmpty() ? event.kind() + " " + event.resource() : event.text();
  }

  private UserTarget<UdpAddress> target(Device device) {
    UserTarget<UdpAddress> target =
        new UserTarget<>(
            new UdpAddress(targets.traps().getAddress(), targets.traps().getPort()),
            new OctetString(users.traps().name()),
            device.engine().getValue(),
            SecurityLevel.AUTH_PRIV);
    target.setVersion(SnmpConstants.version3);
    return target;
  }

  private void inform(Device device, PDU pdu) throws IOException {
    UserTarget<UdpAddress> target = target(device);
    target.setAuthoritativeEngineID(new byte[0]);
    target.setTimeout(REPEAT_AFTER_MILLIS);
    target.setRetries(REPEATS);
    informer(device).send(pdu, target, null, new Forget());
  }

  private Snmp informer(Device device) throws IOException {
    Snmp known = informers.get(device.name());
    if (known != null) {
      return known;
    }
    USM keys = device.users();
    keys.addUser(users.traps().keys());
    MessageDispatcherImpl dispatcher = Device.dispatcher(keys);
    Snmp made = new Snmp(dispatcher, new DefaultUdpTransportMapping(new UdpAddress(address, 0)));
    made.listen();
    Snmp first = informers.putIfAbsent(device.name(), made);
    if (first != null) {
      made.close();
      return first;
    }
    return made;
  }

  private static final class Forget implements ResponseListener {
    @Override
    public <A extends Address> void onResponse(ResponseEvent<A> answer) {
      ((Snmp) answer.getSource()).cancel(answer.getRequest(), this);
    }
  }

  private void post(String element, String body) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(targets.ves())
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/json")
            .POST(BodyPublishers.ofString(body));
    Optional.ofNullable(vesLogins.get(element))
        .ifPresent(login -> request.header("Authorization", login));
    ves.sendAsync(request.build(), BodyHandlers.discarding());
  }

  private void write(String element, Messages.File file) throws IOException {
    Path folder = Files.createDirectories(inbox.resolve(element));
    Path half = Files.createTempFile(inbox, "half", ".tmp");
    Files.writeString(half, file.content());
    Files.move(half, folder.resolve(file.name()), StandardCopyOption.ATOMIC_MOVE);
  }

  @Override
  public void close() throws IOException {
    for (Agent agent : agents.values()) {
      agent.close();
    }
    for (Snmp informer : informers.values()) {
      informer.close();
    }
    traps.close();
    syslog.close();
    ves.shutdownNow();
  }
}

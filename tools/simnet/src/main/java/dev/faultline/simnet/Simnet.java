package dev.faultline.simnet;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

public final class Simnet {

  static final String POLLER = "fl-poller";
  static final String TRAPS = "fl-trap";

  private Simnet() {}

  public static void main(String[] arguments)
      throws IOException, GeneralSecurityException, InterruptedException {
    Map<String, String> given =
        Arrays.stream(arguments)
            .map(argument -> argument.split("=", 2))
            .collect(Collectors.toMap(pair -> pair[0], pair -> pair[1]));
    Path networks = Path.of(needed(given, "network"));
    Path secrets = Path.of(needed(given, "secrets"));
    Path data = Path.of(needed(given, "data"));
    Path scenarios = Path.of(needed(given, "scenarios"));
    int most = Integer.parseInt(given.getOrDefault("agents", "220"));
    Optional<Drift> drift =
        given.getOrDefault("drift", "false").equals("true")
            ? Optional.of(Drift.read(scenarios.resolve("drift.yaml")))
            : Optional.empty();
    Operator.Users users =
        new Operator.Users(
            new SnmpUser(
                POLLER,
                secret(secrets, "snmp_poller_auth"),
                secret(secrets, "snmp_poller_privacy")),
            new SnmpUser(
                TRAPS, secret(secrets, "snmp_trap_auth"), secret(secrets, "snmp_trap_privacy")));
    SSLContext trust =
        given.containsKey("trust")
            ? trusting(Path.of(given.get("trust")))
            : SSLContext.getDefault();
    List<Operator> operators = new ArrayList<>();
    int agents = 0;
    for (String part : needed(given, "operators").split(",")) {
      String[] operator = part.split("[@>]");
      Targets targets =
          Targets.of(
              operator[2],
              Integer.parseInt(given.getOrDefault("traps", "1162")),
              Integer.parseInt(given.getOrDefault("syslog", "5514")),
              given.getOrDefault("ves", "https://{host}:21102/eventListener/v7"));
      NetworkModel network =
          NetworkModel.read(networks, operator[0]).with(drift).limitedTo(most - agents);
      agents += network.agents().size();
      Path inbox = Files.createDirectories(data.resolve("pm/inbox").resolve(operator[0]));
      operators.add(
          new Operator(
              InetAddress.getByName(operator[1]),
              network,
              users,
              targets,
              inbox,
              Clock.systemUTC(),
              trust));
    }
    Stage stage = new Stage(operators, scenarios, data.resolve("truth"), Clock.systemUTC());
    String first = needed(given, "operators").split("@", 2)[0];
    new Control(
        new InetSocketAddress(Integer.parseInt(given.getOrDefault("control", "21140"))),
        stage,
        secret(secrets, "simnet_token"),
        networks.resolve(first + ".csv"));
    System.out.println(agents + " agents answer");
    Thread.currentThread().join();
  }

  private static String needed(Map<String, String> given, String name) {
    return Optional.ofNullable(given.get(name))
        .orElseThrow(
            () ->
                new IllegalArgumentException(
                    "usage: simnet network=<folder> secrets=<folder> data=<folder>"
                        + " scenarios=<folder> operators=<slug>@<own address>><target>,..."
                        + " [traps=<port>] [syslog=<port>] [ves=<address>] [control=<port>]"
                        + " [trust=<certificate of the collector>]"
                        + " [agents=<most>] [drift=true]; missing: "
                        + name));
  }

  private static SSLContext trusting(Path certificate)
      throws IOException, GeneralSecurityException {
    KeyStore known = KeyStore.getInstance(KeyStore.getDefaultType());
    known.load(null, null);
    try (var pem = Files.newInputStream(certificate)) {
      known.setCertificateEntry(
          "collector", CertificateFactory.getInstance("X.509").generateCertificate(pem));
    }
    TrustManagerFactory managers =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    managers.init(known);
    SSLContext trust = SSLContext.getInstance("TLSv1.3");
    trust.init(null, managers.getTrustManagers(), null);
    return trust;
  }

  private static String secret(Path folder, String name) throws IOException {
    return Files.readString(folder.resolve(name)).strip();
  }
}

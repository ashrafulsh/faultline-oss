package dev.faultline.simnet;

import dev.faultline.simnet.Agent.Poller;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import org.snmp4j.smi.UdpAddress;

public final class Simnet {

  static final String POLLER = "fl-poller";

  private Simnet() {}

  public static void main(String[] arguments) throws IOException, InterruptedException {
    if (arguments.length < 3) {
      throw new IllegalArgumentException(
          "usage: simnet <folder of the network> <folder of secrets> <operator>=<address>...");
    }
    Path secrets = Path.of(arguments[1]);
    Poller poller =
        new Poller(
            POLLER, secret(secrets, "snmp_poller_auth"), secret(secrets, "snmp_poller_privacy"));
    int agents = 0;
    for (int place = 2; place < arguments.length; place++) {
      String[] operator = arguments[place].split("=", 2);
      InetAddress address = InetAddress.getByName(operator[1]);
      for (Element element : NetworkModel.read(Path.of(arguments[0]), operator[0]).agents()) {
        new Agent(element, new UdpAddress(address, element.agentPort()), poller, Clock.systemUTC());
        agents++;
      }
    }
    System.out.println(agents + " agents answer");
    Thread.currentThread().join();
  }

  private static String secret(Path folder, String name) throws IOException {
    return Files.readString(folder.resolve(name)).strip();
  }
}

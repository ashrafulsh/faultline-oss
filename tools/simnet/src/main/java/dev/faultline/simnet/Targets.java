package dev.faultline.simnet;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.UnknownHostException;

record Targets(InetSocketAddress traps, InetSocketAddress syslog, URI ves) {

  private static final byte[] DEVICES = {10, (byte) 211, 7};

  Targets {
    allowed(traps.getAddress());
    allowed(syslog.getAddress());
    allowed(address(ves.getHost()));
  }

  static Targets of(String host, int traps, int syslog, String ves) {
    InetAddress address = address(host);
    return new Targets(
        new InetSocketAddress(address, traps),
        new InetSocketAddress(address, syslog),
        URI.create(ves.replace("{host}", address.getHostAddress())));
  }

  private static void allowed(InetAddress address) {
    byte[] octets = address.getAddress();
    boolean isDevices =
        octets.length == 4
            && octets[0] == DEVICES[0]
            && octets[1] == DEVICES[1]
            && octets[2] == DEVICES[2];
    boolean isHere = octets.length == 4 && octets[0] == 127;
    if (!isDevices && !isHere) {
      throw new IllegalArgumentException(
          "the simulator never sends to "
              + address.getHostAddress()
              + ", only to 10.211.7.0/24 and 127.0.0.0/8");
    }
  }

  private static InetAddress address(String host) {
    try {
      return InetAddress.getByName(host);
    } catch (UnknownHostException unknown) {
      throw new IllegalArgumentException("no address for " + host, unknown);
    }
  }
}

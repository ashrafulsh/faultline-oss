package dev.faultline.spikes;

import java.io.IOException;
import java.net.InetAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.locks.LockSupport;
import org.snmp4j.PDU;
import org.snmp4j.Snmp;
import org.snmp4j.UserTarget;
import org.snmp4j.smi.OctetString;
import org.snmp4j.smi.UdpAddress;
import org.snmp4j.transport.DefaultUdpTransportMapping;

final class TrapSender {

  private static final int FIRST_UNKNOWN_DEVICE = 1_000_000;
  private static final long MOST_MILLIS_PER_THOUSAND = 1_020;

  private record Device(SnmpEngine engine, Snmp session, UserTarget<UdpAddress> target) {}

  private TrapSender() {}

  static void run(String host, int count, int perSecond, int unknown) throws Exception {
    UdpAddress receiver = new UdpAddress(InetAddress.getByName(host), TrapReceiver.PORT);
    try (ExecutorService threads = Executors.newFixedThreadPool(2)) {
      Future<?> strangers =
          threads.submit(
              () -> {
                Thread.sleep(Duration.ofSeconds(2));
                send(receiver, FIRST_UNKNOWN_DEVICE, unknown, perSecond);
                return null;
              });
      send(receiver, 0, count, perSecond);
      strangers.get();
    }
  }

  private static void send(UdpAddress receiver, int firstDevice, int count, int perSecond)
      throws IOException {
    List<Device> devices = new ArrayList<>();
    DefaultUdpTransportMapping transport = new DefaultUdpTransportMapping();
    for (int number = 0; number < TrapReceiver.DEVICES; number++) {
      OctetString id = SnmpEngine.deviceEngine(firstDevice + number);
      SnmpEngine engine = new SnmpEngine(id, 1).user(TrapReceiver.USER, id);
      devices.add(
          new Device(
              engine,
              engine.sender(transport),
              SnmpEngine.target(receiver, TrapReceiver.USER, id)));
    }
    long started = System.nanoTime();
    for (int sent = 0; sent < count; sent++) {
      long due = started + sent * 1_000_000_000L / perSecond;
      while (System.nanoTime() < due) {
        LockSupport.parkNanos(due - System.nanoTime());
      }
      int number = sent % devices.size();
      Device device = devices.get(number);
      device
          .engine()
          .send(device.session(), PDU.TRAP, device.target(), firstDevice + number + ":" + sent);
    }
    long took = (System.nanoTime() - started) / 1_000_000;
    System.err.printf("sent %d in %d ms%n", count, took);
    if (took > count * MOST_MILLIS_PER_THOUSAND / perSecond) {
      throw new IllegalStateException("the sender is slower than " + perSecond + " per second");
    }
  }
}

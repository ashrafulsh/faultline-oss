package dev.faultline.spikes;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.snmp4j.CommandResponder;
import org.snmp4j.CommandResponderEvent;
import org.snmp4j.MessageException;
import org.snmp4j.PDU;
import org.snmp4j.Snmp;
import org.snmp4j.UserTarget;
import org.snmp4j.event.ResponseEvent;
import org.snmp4j.mp.StatusInformation;
import org.snmp4j.security.UsmTimeEntry;
import org.snmp4j.smi.Address;
import org.snmp4j.smi.OctetString;
import org.snmp4j.smi.UdpAddress;
import org.snmp4j.transport.DefaultUdpTransportMapping;

final class InformSpike {

  static final OctetString OUR_ENGINE = SnmpEngine.deviceEngine(0x0fffffff);

  private static final OctetString DEVICE_ENGINE = SnmpEngine.deviceEngine(7);
  private static final int RECEIVE_BUFFER = 1 << 20;
  private static final int DATAGRAM = 8_192;

  private InformSpike() {}

  static void receive(String topic, int boots) throws IOException, InterruptedException {
    KafkaProducer<String, String> producer = EventTopic.producer();
    producer.partitionsFor(topic);
    new SnmpEngine(OUR_ENGINE, boots)
        .user("bound-to-us", OUR_ENGINE)
        .user("fleet", OUR_ENGINE)
        .user("bound-to-device", DEVICE_ENGINE)
        .listen(TrapReceiver.PORT, RECEIVE_BUFFER, new AnswerAfterPublish(producer, topic));
    System.err.println("listening");
    Thread.currentThread().join();
  }

  static void beADeviceThatNeverRestarts(String host) throws IOException, InterruptedException {
    UdpAddress receiver = new UdpAddress(InetAddress.getByName(host), TrapReceiver.PORT);
    SnmpEngine device = new SnmpEngine(DEVICE_ENGINE, 1).user("fleet", OUR_ENGINE);
    Snmp session = device.sender(new DefaultUdpTransportMapping());
    session.listen();
    UserTarget<UdpAddress> target = SnmpEngine.target(receiver, "fleet", OUR_ENGINE);
    target.setTimeout(1_000);
    target.setRetries(0);
    for (int number = 1; ; number++) {
      ResponseEvent<UdpAddress> answer =
          device.send(session, PDU.INFORM, target, "fleet:" + number);
      PDU response = answer.getResponse();
      boolean answered = response != null && response.getType() == PDU.RESPONSE;
      System.err.println((answered ? "answered " : "no answer ") + number);
      Thread.sleep(500);
    }
  }

  static void replay() throws IOException, InterruptedException {
    byte[] trap = oneTrapAsSent();
    boolean whenForgotten = accepts(trap, null);
    boolean whenYoung = accepts(trap, 100);
    boolean refusedWhenOld = !accepts(trap, 200);
    new Report("S3 replay")
        .expect("acceptedWhenTheTimeIsForgotten", whenForgotten, whenForgotten)
        .expect("acceptedWhen100SecondsOld", whenYoung, whenYoung)
        .expect("refusedWhen200SecondsOld", refusedWhenOld, refusedWhenOld)
        .print();
    System.exit(0);
  }

  private static byte[] oneTrapAsSent() throws IOException {
    try (DatagramSocket wire = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
      SnmpEngine device = new SnmpEngine(DEVICE_ENGINE, 1).user("trap", DEVICE_ENGINE);
      UdpAddress address = new UdpAddress(wire.getLocalAddress(), wire.getLocalPort());
      device.send(
          device.sender(new DefaultUdpTransportMapping()),
          PDU.TRAP,
          SnmpEngine.target(address, "trap", DEVICE_ENGINE),
          "replay:1");
      DatagramPacket packet = new DatagramPacket(new byte[DATAGRAM], DATAGRAM);
      wire.receive(packet);
      return Arrays.copyOf(packet.getData(), packet.getLength());
    }
  }

  private static boolean accepts(byte[] trap, Integer secondsSinceItWasSent)
      throws IOException, InterruptedException {
    SnmpEngine receiver = new SnmpEngine(OUR_ENGINE, 2).user("trap", DEVICE_ENGINE);
    if (secondsSinceItWasSent != null) {
      receiver
          .users()
          .getTimeTable()
          .addEntry(new UsmTimeEntry(DEVICE_ENGINE, 1, secondsSinceItWasSent));
    }
    CountDownLatch accepted = new CountDownLatch(1);
    int port;
    try (DatagramSocket free = new DatagramSocket(0)) {
      port = free.getLocalPort();
    }
    receiver.listen(
        port,
        RECEIVE_BUFFER,
        new CommandResponder() {
          @Override
          public <A extends Address> void processPdu(CommandResponderEvent<A> event) {
            accepted.countDown();
          }
        });
    try (DatagramSocket attacker = new DatagramSocket()) {
      attacker.send(new DatagramPacket(trap, trap.length, InetAddress.getLoopbackAddress(), port));
    }
    return accepted.await(Duration.ofSeconds(1).toMillis(), TimeUnit.MILLISECONDS);
  }

  private record AnswerAfterPublish(KafkaProducer<String, String> producer, String topic)
      implements CommandResponder {

    @Override
    public <A extends Address> void processPdu(CommandResponderEvent<A> event) {
      if (event.getPDU().getType() != PDU.INFORM) {
        return;
      }
      event.setProcessed(true);
      String user = new OctetString(event.getSecurityName()).toString();
      String stored =
          user + " " + event.getPDU().getRequestID() + " " + SnmpEngine.mark(event.getPDU());
      producer.send(
          new ProducerRecord<>(topic, user, stored),
          (place, failure) -> {
            if (failure == null) {
              answer(event);
            } else {
              System.err.println("not published, no answer: " + failure);
            }
          });
    }

    private static <A extends Address> void answer(CommandResponderEvent<A> event) {
      PDU response = (PDU) event.getPDU().clone();
      response.setType(PDU.RESPONSE);
      try {
        event
            .getMessageDispatcher()
            .returnResponsePdu(
                event.getMessageProcessingModel(),
                event.getSecurityModel(),
                event.getSecurityName(),
                event.getSecurityLevel(),
                response,
                event.getMaxSizeResponsePDU(),
                event.getStateReference(),
                new StatusInformation());
      } catch (MessageException lost) {
        System.err.println("answer lost: " + lost.getMessage());
      }
    }
  }
}

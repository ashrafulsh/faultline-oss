package dev.faultline.spikes;

import dev.faultline.spikes.SnmpEngine.BufferedTransport;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.snmp4j.CommandResponder;
import org.snmp4j.CommandResponderEvent;
import org.snmp4j.PDU;
import org.snmp4j.smi.Address;
import org.snmp4j.smi.OctetString;

final class TrapReceiver implements CommandResponder {

  static final int PORT = 10_162;
  static final int DEVICES = 200;
  static final String USER = "faultline";

  private static final int QUEUE_LENGTH = 20_000;
  private static final int BATCH = 500;
  private static final Duration QUIET = Duration.ofSeconds(6);

  private final String topic;
  private final Duration pauseAtTheFirst;
  private final BlockingQueue<String> queue = new ArrayBlockingQueue<>(QUEUE_LENGTH);
  private final AtomicLong received = new AtomicLong();
  private final AtomicLong rejected = new AtomicLong();
  private final AtomicLong notPublished = new AtomicLong();
  private volatile long lastReceived;
  private int longestQueue;

  private TrapReceiver(String topic, Duration pauseAtTheFirst) {
    this.topic = topic;
    this.pauseAtTheFirst = pauseAtTheFirst;
  }

  static void run(
      String topic, int expected, int strangers, int receiveBuffer, Duration pauseAtTheFirst)
      throws Exception {
    new TrapReceiver(topic, pauseAtTheFirst).run(expected, strangers, receiveBuffer);
  }

  private void run(int expected, int strangers, int receiveBuffer) throws Exception {
    SnmpEngine engine = new SnmpEngine(new OctetString("faultline-spike"), 1);
    for (int device = 0; device < DEVICES; device++) {
      engine.user(USER, SnmpEngine.deviceEngine(device));
    }
    OwnSocket socket = new OwnSocket(PORT);
    BufferedTransport transport;
    try (KafkaProducer<String, String> producer = EventTopic.producer()) {
      producer.partitionsFor(topic);
      transport = engine.listen(PORT, receiveBuffer, this);
      socket.watch();
      System.err.println("listening");
      publishUntilQuiet(producer);
    }
    Set<String> stored = new HashSet<>(EventTopic.everything(topic));
    long drops = socket.now().drops();
    boolean measuresLoss = !pauseAtTheFirst.isZero();
    Report report =
        new Report(measuresLoss ? "S2 loss" : "S2")
            .value("received", received.get())
            .expect("queueRejected", rejected.get(), rejected.get() == 0)
            .expect("notPublished", notPublished.get(), notPublished.get() == 0)
            .expect(
                "strangersRefused",
                transport.datagrams() - received.get(),
                transport.datagrams() - received.get() == strangers)
            .value("longestQueue", longestQueue)
            .value("receiveBufferKib", transport.grantedReceiveBuffer() / 1_024)
            .value("mostWaitingKib", socket.mostWaitingBytes() / 1_024)
            .value("mostWaitingAfterMillis", socket.mostWaitingAfterMillis())
            .value("collectionMillis", collectionMillis())
            .value("firstDropAfterMillis", socket.firstDropAfterMillis())
            .value("lastDropAfterMillis", socket.lastDropAfterMillis())
            .expect("droppedByTheSystem", drops, measuresLoss == drops > 0)
            .expect(
                "receivedAndDropped", received.get() + drops, received.get() + drops == expected);
    if (!measuresLoss) {
      report.expect("storedInKafka", stored.size(), stored.size() == expected);
    }
    report.print();
    System.exit(0);
  }

  @Override
  public <A extends Address> void processPdu(CommandResponderEvent<A> event) {
    if (event.getPDU().getType() != PDU.NOTIFICATION) {
      return;
    }
    lastReceived = System.nanoTime();
    if (received.incrementAndGet() == 1 && !pauseAtTheFirst.isZero()) {
      sleep(pauseAtTheFirst);
    }
    lastReceived = System.nanoTime();
    if (!queue.offer(SnmpEngine.mark(event.getPDU()))) {
      rejected.incrementAndGet();
    }
  }

  private void publishUntilQuiet(KafkaProducer<String, String> producer)
      throws InterruptedException {
    List<String> batch = new ArrayList<>(BATCH);
    while (received.get() == 0 || System.nanoTime() - lastReceived < QUIET.toNanos()) {
      longestQueue = Math.max(longestQueue, queue.size());
      String first = queue.poll(200, TimeUnit.MILLISECONDS);
      if (first != null) {
        batch.add(first);
        queue.drainTo(batch, BATCH - 1);
        batch.forEach(
            mark ->
                producer.send(
                    new ProducerRecord<>(topic, mark.substring(0, mark.indexOf(':')), mark),
                    (stored, failure) -> {
                      if (failure != null) {
                        notPublished.incrementAndGet();
                      }
                    }));
        batch.clear();
      }
    }
    producer.flush();
  }

  private static long collectionMillis() {
    return ManagementFactory.getGarbageCollectorMXBeans().stream()
        .mapToLong(GarbageCollectorMXBean::getCollectionTime)
        .sum();
  }

  private static void sleep(Duration time) {
    try {
      Thread.sleep(time);
    } catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
    }
  }
}

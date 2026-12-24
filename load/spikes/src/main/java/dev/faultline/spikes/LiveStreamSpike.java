package dev.faultline.spikes;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Iterator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

final class LiveStreamSpike {

  private static final String PATH = "/api/fault/v1/stream";
  private static final int PORT = 21_104;
  private static final int CLIENTS = 200;
  private static final int UPDATES_PER_SECOND = 4;
  private static final int MOST_P95_MILLIS = 1_000 / UPDATES_PER_SECOND;
  private static final String ALARM = "x".repeat(300);

  private LiveStreamSpike() {}

  static void serve() throws IOException {
    HttpServer server = HttpServer.create(new InetSocketAddress(PORT), CLIENTS);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext(PATH, LiveStreamSpike::stream);
    server.start();
    System.err.println("listening");
  }

  private static void stream(HttpExchange exchange) throws IOException {
    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
    exchange.sendResponseHeaders(200, 0);
    try (OutputStream body = exchange.getResponseBody()) {
      long started = System.nanoTime();
      long firstDue = microsNow();
      for (long number = 0; ; number++) {
        long due = started + number * 1_000_000_000L / UPDATES_PER_SECOND;
        TimeUnit.NANOSECONDS.sleep(due - System.nanoTime());
        body.write(
            "id: %d\ndata: %d %d %s\n\n"
                .formatted(
                    number, number, firstDue + number * 1_000_000 / UPDATES_PER_SECOND, ALARM)
                .getBytes(UTF_8));
        body.flush();
      }
    } catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
    }
  }

  static void listen(String gateway, Duration length) throws Exception {
    AtomicIntegerArray delays = new AtomicIntegerArray(60_001);
    AtomicLong gaps = new AtomicLong();
    AtomicLong failures = new AtomicLong();
    URI address = URI.create("http://" + gateway + PATH);
    Instant end = Instant.now().plus(length);
    try (HttpClient client = HttpClient.newHttpClient();
        ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int number = 0; number < CLIENTS; number++) {
        threads.submit(
            () -> {
              try {
                read(client, address, end, delays, gaps);
              } catch (IOException | InterruptedException | RuntimeException failure) {
                System.err.println(failure);
                failures.incrementAndGet();
              }
            });
      }
    }
    long received = 0;
    for (int millis = 0; millis < delays.length(); millis++) {
      received += delays.get(millis);
    }
    long wanted = CLIENTS * UPDATES_PER_SECOND * length.toSeconds();
    int p95 = percentile(delays, received, 95);
    new Report("S5")
        .value("clients", CLIENTS)
        .value("seconds", length.toSeconds())
        .expect("failedClients", failures.get(), failures.get() == 0)
        .expect("updates", received, received >= wanted * 98 / 100)
        .expect("missingUpdates", gaps.get(), gaps.get() == 0)
        .value("p50Millis", percentile(delays, received, 50))
        .expect("p95Millis", p95, p95 <= MOST_P95_MILLIS)
        .value("p99Millis", percentile(delays, received, 99))
        .value("maxMillis", percentile(delays, received, 100))
        .print();
  }

  private static void read(
      HttpClient client, URI address, Instant end, AtomicIntegerArray delays, AtomicLong gaps)
      throws IOException, InterruptedException {
    HttpResponse<Stream<String>> response =
        client.send(HttpRequest.newBuilder(address).build(), BodyHandlers.ofLines());
    if (response.statusCode() != 200) {
      throw new IOException("status " + response.statusCode());
    }
    long next = 0;
    try (Stream<String> lines = response.body()) {
      Iterator<String> updates = lines.filter(line -> line.startsWith("data: ")).iterator();
      while (Instant.now().isBefore(end)) {
        String[] update = updates.next().split(" ");
        long number = Long.parseLong(update[1]);
        gaps.addAndGet(number - next);
        next = number + 1;
        long millis = (microsNow() - Long.parseLong(update[2])) / 1_000;
        delays.incrementAndGet(Math.clamp(millis, 0, delays.length() - 1));
      }
    }
  }

  private static int percentile(AtomicIntegerArray delays, long total, int percent) {
    long rank = Math.ceilDiv(total * percent, 100);
    long seen = 0;
    for (int millis = 0; millis < delays.length(); millis++) {
      seen += delays.get(millis);
      if (seen >= rank && seen > 0) {
        return millis;
      }
    }
    return delays.length();
  }

  private static long microsNow() {
    return ChronoUnit.MICROS.between(Instant.EPOCH, Instant.now());
  }
}

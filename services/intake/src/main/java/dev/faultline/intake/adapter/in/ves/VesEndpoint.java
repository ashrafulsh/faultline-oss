package dev.faultline.intake.adapter.in.ves;

import dev.faultline.intake.adapter.in.ves.VesDocuments.Refused;
import dev.faultline.intake.application.IntakeCounts;
import dev.faultline.intake.application.VesIntake;
import dev.faultline.intake.domain.AddressRange;
import dev.faultline.intake.domain.Sender;
import dev.faultline.intake.domain.VesEvent;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class VesEndpoint implements Filter {

  private static final Logger LOG = LoggerFactory.getLogger(VesEndpoint.class);
  private static final JsonMapper JSON = JsonMapper.shared();
  private static final String SINGLE = "/eventListener/v7";
  private static final String BATCH = SINGLE + "/eventBatch";
  private static final String BASIC = "Basic ";
  private static final int MOST_BYTES = 1024 * 1024;
  private static final int MOST_LEFT_OVER = 4 * MOST_BYTES;
  private static final Duration TIME_FOR_THE_BODY = Duration.ofSeconds(30);
  private static final Duration TIME_FOR_A_STRANGER = Duration.ofSeconds(5);
  private static final Duration TIME_FOR_A_TURN = Duration.ofSeconds(5);
  private static final Duration TIME_TO_STORE = Duration.ofSeconds(10);
  private static final String AGAIN_LATER = "5";

  private record Login(String user, String secret) {}

  private final VesConnector connector;
  private final VesDocuments documents;
  private final VesIntake intake;
  private final IntakeCounts counts;
  private final BodyRoom room = new BodyRoom();
  private final Semaphore turn = new Semaphore(1, true);

  VesEndpoint(
      VesConnector connector, VesDocuments documents, VesIntake intake, IntakeCounts counts) {
    this.connector = connector;
    this.documents = documents;
    this.intake = intake;
    this.counts = counts;
  }

  @Override
  public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
      throws IOException, ServletException {
    if (request.getLocalPort() == connector.port()) {
      handle((HttpServletRequest) request, (HttpServletResponse) response);
    } else {
      chain.doFilter(request, response);
    }
  }

  private void handle(HttpServletRequest request, HttpServletResponse response) throws IOException {
    Body body = new Body(request);
    try {
      take(request, response, body);
      answer(response, 202, null);
    } catch (Refused refused) {
      body.skip(refused.code() == 401 ? TIME_FOR_A_STRANGER : TIME_FOR_THE_BODY);
      answer(response, refused.code(), refused.text());
    } catch (InterruptedException ending) {
      Thread.currentThread().interrupt();
      answer(response, 503, "Faultline ends. Send it again.");
    } catch (RuntimeException failure) {
      LOG.error("a VES request failed", failure);
      answer(response, 500, "Faultline could not take this.");
    } finally {
      body.release();
    }
  }

  private void take(HttpServletRequest request, HttpServletResponse response, Body body)
      throws Refused, InterruptedException {
    if (!intake.isReady()) {
      throw later("Faultline has just started. Send it again.");
    }
    Sender sender = sender(request, response);
    String path = request.getRequestURI();
    if (!path.equals(SINGLE) && !path.equals(BATCH)) {
      throw new Refused(404, "Send events to " + SINGLE + " or " + BATCH + ".");
    }
    if (!request.getMethod().equals("POST")) {
      response.setHeader("Allow", "POST");
      throw new Refused(405, "Send events with POST.");
    }
    if (!isStored(receive(sender, body, path.equals(BATCH)))) {
      throw later("Faultline could not store this. Send it again.");
    }
  }

  private Sender sender(HttpServletRequest request, HttpServletResponse response) throws Refused {
    String address = AddressRange.sender(InetAddress.ofLiteral(request.getRemoteAddr()));
    Login login = login(request.getHeader("Authorization")).orElse(null);
    long wait = login == null ? 0 : intake.secondsToWait(login.user(), address);
    if (wait > 0) {
      response.setHeader("Retry-After", Long.toString(wait));
      throw new Refused(401, "Too many wrong passwords. Wait " + wait + " seconds.");
    }
    return Optional.ofNullable(login)
        .flatMap(given -> intake.login(given.user(), given.secret(), address))
        .orElseThrow(
            () -> {
              response.setHeader("WWW-Authenticate", "Basic realm=\"VES\", charset=\"UTF-8\"");
              return new Refused(401, "The user or the password is wrong.");
            });
  }

  private static Optional<Login> login(@Nullable String header) {
    if (header == null || !header.regionMatches(true, 0, BASIC, 0, BASIC.length())) {
      return Optional.empty();
    }
    try {
      String[] pair =
          new String(
                  Base64.getDecoder().decode(header.substring(BASIC.length()).strip()),
                  StandardCharsets.UTF_8)
              .split(":", 2);
      return pair.length == 2 ? Optional.of(new Login(pair[0], pair[1])) : Optional.empty();
    } catch (IllegalArgumentException unreadable) {
      return Optional.empty();
    }
  }

  private CompletableFuture<Boolean> receive(Sender sender, Body body, boolean isBatch)
      throws Refused, InterruptedException {
    try {
      return inTurn(sender, body.read(sender.tenant()), isBatch);
    } catch (Refused refused) {
      if (refused.code() == 400 || refused.code() == 413) {
        intake.malformed(sender);
      }
      throw refused;
    }
  }

  private CompletableFuture<Boolean> inTurn(Sender sender, byte[] body, boolean isBatch)
      throws Refused, InterruptedException {
    if (!turn.tryAcquire(TIME_FOR_A_TURN.toMillis(), TimeUnit.MILLISECONDS)) {
      throw later("Too much comes at once. Send it again.");
    }
    try {
      List<VesEvent> events = documents.read(body, isBatch);
      return intake.receive(sender, events, body.length);
    } finally {
      turn.release();
    }
  }

  private static boolean isStored(CompletableFuture<Boolean> result) throws InterruptedException {
    try {
      return result.get(TIME_TO_STORE.toMillis(), TimeUnit.MILLISECONDS);
    } catch (TimeoutException | ExecutionException notYet) {
      return false;
    }
  }

  private static Refused later(String text) {
    return new Refused(503, text);
  }

  private void answer(HttpServletResponse response, int code, @Nullable String text)
      throws IOException {
    counts.answeredVes(code);
    response.setStatus(code);
    response.setHeader("X-MinorVersion", "2");
    response.setHeader("X-PatchVersion", "1");
    response.setHeader("X-LatestVersion", "7.2.1");
    if (code == 503) {
      response.setHeader("Retry-After", AGAIN_LATER);
    }
    byte[] content = text == null ? new byte[0] : JSON.writeValueAsBytes(fault(text));
    if (content.length > 0) {
      response.setContentType("application/json");
    }
    response.setContentLength(content.length);
    response.getOutputStream().write(content);
  }

  private static Map<String, Object> fault(String text) {
    return Map.of(
        "requestError", Map.of("serviceException", Map.of("messageId", "SVC0001", "text", text)));
  }

  private final class Body {

    private final HttpServletRequest request;
    private final long begin = System.nanoTime();
    private @Nullable UUID operator;
    private int taken;

    Body(HttpServletRequest request) {
      this.request = request;
    }

    byte[] read(UUID from) throws Refused {
      operator = from;
      if (request.getContentLengthLong() > MOST_BYTES) {
        throw tooLarge();
      }
      ByteArrayOutputStream content = new ByteArrayOutputStream();
      try {
        InputStream input = request.getInputStream();
        byte[] part = new byte[BodyRoom.PART];
        for (int length = input.read(part); length >= 0; length = input.read(part)) {
          if (content.size() + length > MOST_BYTES) {
            throw tooLarge();
          }
          makeRoomFor(from, content.size() + length);
          content.write(part, 0, length);
          if (!isWithin(TIME_FOR_THE_BODY)) {
            throw new Refused(408, "The body did not arrive within 30 seconds.");
          }
        }
      } catch (IOException gone) {
        throw new Refused(408, "The body did not arrive.");
      }
      return content.toByteArray();
    }

    private void makeRoomFor(UUID from, int bytes) throws Refused {
      int wanted = Math.ceilDiv(bytes, BodyRoom.PART) - taken;
      if (wanted > 0) {
        if (!room.take(from, wanted)) {
          throw later("Too much comes at once. Send it again.");
        }
        taken += wanted;
      }
    }

    private static Refused tooLarge() {
      return new Refused(413, "The body may have 1 MiB at most.");
    }

    private boolean isWithin(Duration time) {
      return System.nanoTime() - begin < time.toNanos();
    }

    void skip(Duration time) {
      try {
        InputStream input = request.getInputStream();
        byte[] part = new byte[BodyRoom.PART];
        int skipped = 0;
        int length = 0;
        while (length >= 0 && skipped < MOST_LEFT_OVER && isWithin(time)) {
          skipped += length;
          length = input.read(part);
        }
      } catch (IOException gone) {
        LOG.debug("a sender went away before its answer", gone);
      }
    }

    void release() {
      if (operator != null) {
        room.giveBack(operator, taken);
        taken = 0;
      }
    }
  }
}

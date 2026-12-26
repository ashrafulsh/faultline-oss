package dev.faultline.platform.web;

import dev.faultline.platform.tenancy.Tenant;
import dev.faultline.platform.tenancy.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.DefaultTransactionDefinition;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.util.ContentCachingResponseWrapper;
import tools.jackson.databind.json.JsonMapper;

public final class IdempotentCalls {

  interface Handling {
    @Nullable ModelAndView run(HttpServletRequest request, HttpServletResponse response)
        throws Exception;
  }

  private record Caller(UUID tenant, String actor, String key) {}

  private record Earlier(byte[] requestHash, int status, String headers, String body) {}

  public static final Duration KEPT = Duration.ofHours(24);

  private static final String HEADER = "Idempotency-Key";
  private static final String REPLAYED = "Idempotency-Replayed";
  private static final Pattern KEY = Pattern.compile("[A-Za-z0-9_-]{8,64}");
  static final int MEBIBYTE = 1024 * 1024;
  private static final int PART = 64 * 1024;
  private static final Duration TIME_TO_ARRIVE = Duration.ofMinutes(1);
  private static final Duration PATIENCE = Duration.ofSeconds(3);
  private static final List<String> KEPT_HEADERS =
      List.of(HttpHeaders.CONTENT_TYPE, HttpHeaders.LOCATION, HttpHeaders.ETAG);
  private static final JsonMapper JSON = JsonMapper.shared();

  private final JdbcClient database;
  private final PlatformTransactionManager transactions;
  private final Clock clock;
  private final UnaryOperator<byte[]> seal;
  private final Semaphore largeOnes = new Semaphore(1);

  IdempotentCalls(
      JdbcClient database,
      PlatformTransactionManager transactions,
      Clock clock,
      UnaryOperator<byte[]> seal) {
    this.database = database;
    this.transactions = transactions;
    this.clock = clock;
    this.seal = seal;
  }

  @Nullable ModelAndView handle(
      HttpServletRequest request, HttpServletResponse response, int mebibytes, Handling handling)
      throws Exception {
    String key = request.getHeader(HEADER);
    if (key == null || !KEY.matcher(key).matches()) {
      throw Problems.refusal(
          HttpStatus.BAD_REQUEST,
          "idempotency-key-missing",
          "Send the header Idempotency-Key with 8 to 64 letters, digits, - or _.");
    }
    if (mebibytes == 1) {
      return handle(key, request, response, mebibytes, handling);
    }
    if (!largeOnes.tryAcquire(PATIENCE.toMillis(), TimeUnit.MILLISECONDS)) {
      throw Problems.refusal(
          HttpStatus.SERVICE_UNAVAILABLE, "busy", "Another large file is being taken. Try again.");
    }
    try {
      return handle(key, request, response, mebibytes, handling);
    } finally {
      largeOnes.release();
    }
  }

  private @Nullable ModelAndView handle(
      String key,
      HttpServletRequest request,
      HttpServletResponse response,
      int mebibytes,
      Handling handling)
      throws Exception {
    int largest = mebibytes * MEBIBYTE;
    byte[] body = read(request.getInputStream(), largest + 1, clock);
    if (body.length > largest) {
      throw Problems.refusal(
          HttpStatus.CONTENT_TOO_LARGE,
          "content-too-large",
          "This request may carry " + mebibytes + " MiB at most.");
    }
    UUID tenant = TenantContext.current().orElse(Tenant.PLATFORM);
    Caller caller = new Caller(tenant, request.getUserPrincipal().getName(), key);
    KeptRequest kept = new KeptRequest(request, body);
    return TenantContext.<@Nullable ModelAndView, Exception>call(
        tenant,
        () -> inOneTransaction(caller, seal.apply(hash(request, body)), kept, response, handling));
  }

  static byte[] read(InputStream content, int most, Clock clock) throws IOException {
    Instant end = clock.instant().plus(TIME_TO_ARRIVE);
    ByteArrayOutputStream body = new ByteArrayOutputStream();
    byte[] part = new byte[PART];
    int length = content.read(part);
    while (length >= 0 && body.size() < most) {
      body.write(part, 0, Math.min(length, most - body.size()));
      if (clock.instant().isAfter(end)) {
        throw Problems.refusal(
            HttpStatus.REQUEST_TIMEOUT, "too-slow", "The body did not arrive within a minute.");
      }
      length = content.read(part);
    }
    return body.toByteArray();
  }

  private @Nullable ModelAndView inOneTransaction(
      Caller caller,
      byte[] requestHash,
      HttpServletRequest request,
      HttpServletResponse response,
      Handling handling)
      throws Exception {
    ContentCachingResponseWrapper answer = new ContentCachingResponseWrapper(response);
    TransactionStatus transaction = transactions.getTransaction(new DefaultTransactionDefinition());
    ModelAndView result;
    try {
      result = once(caller, requestHash, request, answer, handling);
      if (!isDone(answer)) {
        transaction.setRollbackOnly();
      }
    } catch (Throwable failure) {
      transactions.rollback(transaction);
      throw failure;
    }
    transactions.commit(transaction);
    answer.copyBodyToResponse();
    return result;
  }

  private @Nullable ModelAndView once(
      Caller caller,
      byte[] requestHash,
      HttpServletRequest request,
      ContentCachingResponseWrapper answer,
      Handling handling)
      throws Exception {
    if (!lock(caller)) {
      throw stillRunning();
    }
    Earlier earlier = earlier(caller);
    if (earlier != null) {
      if (!MessageDigest.isEqual(earlier.requestHash(), requestHash)) {
        throw Problems.refusal(
            HttpStatus.UNPROCESSABLE_CONTENT,
            "idempotency-mismatch",
            "This Idempotency-Key belongs to another request. Use a new one.");
      }
      replay(earlier, answer);
      return null;
    }
    ModelAndView result = handling.run(request, answer);
    if (isDone(answer) && store(caller, requestHash, answer) == 0) {
      throw stillRunning();
    }
    return result;
  }

  private static boolean isDone(HttpServletResponse answer) {
    return answer.getStatus() / 100 == 2;
  }

  private boolean lock(Caller caller) {
    return database
        .sql("select pg_try_advisory_xact_lock(hashtextextended(?, 0))")
        .param(caller.tenant() + " " + caller.actor() + " " + caller.key())
        .query(Boolean.class)
        .single();
  }

  private @Nullable Earlier earlier(Caller caller) {
    return database
        .sql(
            """
            select request_hash, status, headers, body
              from idempotency_key
             where tenant_id = ? and actor = ? and key = ? and created_at > ?
            """)
        .params(
            caller.tenant(),
            caller.actor(),
            caller.key(),
            Timestamp.from(clock.instant().minus(KEPT)))
        .query(Earlier.class)
        .optional()
        .orElse(null);
  }

  private int store(Caller caller, byte[] requestHash, ContentCachingResponseWrapper answer) {
    Map<String, String> headers = new LinkedHashMap<>();
    KEPT_HEADERS.forEach(
        name -> {
          String value = answer.getHeader(name);
          if (value != null) {
            headers.put(name, value);
          }
        });
    return database
        .sql(
            """
            insert into idempotency_key as known
              (tenant_id, actor, key, request_hash, status, headers, body, created_at)
            values (?, ?, ?, ?, ?, ?::jsonb, ?, ?)
            on conflict (tenant_id, actor, key) do update
               set request_hash = excluded.request_hash, status = excluded.status,
                   headers = excluded.headers, body = excluded.body, created_at = excluded.created_at
             where known.created_at <= ?
            """)
        .params(
            caller.tenant(),
            caller.actor(),
            caller.key(),
            requestHash,
            answer.getStatus(),
            JSON.writeValueAsString(headers),
            new String(answer.getContentAsByteArray(), StandardCharsets.UTF_8),
            Timestamp.from(clock.instant()),
            Timestamp.from(clock.instant().minus(KEPT)))
        .update();
  }

  private static void replay(Earlier earlier, ContentCachingResponseWrapper answer)
      throws IOException {
    answer.setStatus(earlier.status());
    answer.setHeader(REPLAYED, "true");
    JSON.readTree(earlier.headers())
        .forEachEntry((name, value) -> answer.setHeader(name, value.asString()));
    answer.getOutputStream().write(earlier.body().getBytes(StandardCharsets.UTF_8));
  }

  private static ErrorResponseException stillRunning() {
    return Problems.refusal(
        HttpStatus.CONFLICT,
        "in-progress",
        "The same request is still running. Ask again in a moment.");
  }

  private static byte[] hash(HttpServletRequest request, byte[] body) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      String target =
          request.getMethod() + " " + request.getRequestURI() + "?" + request.getQueryString();
      digest.update(target.getBytes(StandardCharsets.UTF_8));
      digest.update((byte) 0);
      return digest.digest(body);
    } catch (NoSuchAlgorithmException missing) {
      throw new IllegalStateException(missing);
    }
  }
}

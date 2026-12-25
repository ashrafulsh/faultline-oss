package dev.faultline.platform.audit;

import static java.util.stream.Collectors.joining;

import com.fasterxml.jackson.annotation.JsonRawValue;
import dev.faultline.platform.audit.AuditEntries.Entry;
import dev.faultline.platform.audit.AuditEntries.Filter;
import dev.faultline.platform.audit.AuditEntries.Place;
import dev.faultline.platform.audit.AuditEntries.Verdict;
import dev.faultline.platform.identity.Permission;
import dev.faultline.platform.identity.PlatformEndpoint;
import dev.faultline.platform.identity.RequiresPermission;
import dev.faultline.platform.web.OnlyReads;
import dev.faultline.platform.web.Problems;
import dev.faultline.platform.web.Problems.FieldError;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Metrics;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/${spring.application.name}/v1/audit-events")
class AuditController {

  record AuditPage(List<AuditEvent> items, @Nullable String nextCursor) {}

  record AuditEvent(
      UUID id,
      Instant at,
      @Nullable String actorId,
      @Nullable String actorName,
      @Nullable String actorAddress,
      String action,
      String objectType,
      String objectId,
      @JsonRawValue @Nullable String before,
      @JsonRawValue @Nullable String after,
      @Nullable String reason,
      @Nullable String traceId,
      @Nullable Long seq) {}

  record VerifyFrom(@Nullable Long after) {}

  private static final int MOST = 200;
  private static final int MOST_EXPORTED = 10_000;
  private static final int LONGEST_FILTER = 200;
  private static final Instant EARLIEST = Instant.EPOCH;
  private static final Instant LATEST = Instant.parse("9999-01-01T00:00:00Z");
  private static final String FORMULA = "=+-@\t\r\n";
  private static final String TITLES =
      "time,person,address,action,object type,object,before,after,reason,trace id,number";

  private static final String BYTE_ORDER = "\uFEFF";
  private static final int PLACES = 2;

  private final AuditEntries entries;
  private static final Logger LOG = LoggerFactory.getLogger(AuditController.class);

  private final Semaphore places = new Semaphore(PLACES);
  private final Counter broken = Metrics.counter("faultline.audit.broken");

  AuditController(AuditEntries entries) {
    this.entries = entries;
  }

  @GetMapping
  @PlatformEndpoint(alsoTenants = true)
  @RequiresPermission(Permission.AUDIT_READ)
  AuditPage list(
      @RequestParam @Nullable String from,
      @RequestParam @Nullable String to,
      @RequestParam @Nullable String actor,
      @RequestParam @Nullable String action,
      @RequestParam @Nullable String objectId,
      @RequestParam(defaultValue = "50") int limit,
      @RequestParam @Nullable String cursor) {
    if (limit < 1 || limit > MOST) {
      throw Problems.invalid("/limit", "limit must be between 1 and " + MOST);
    }
    List<Entry> found =
        entries.newest(filter(from, to, actor, action, objectId), place(cursor), limit + 1);
    boolean isLast = found.size() <= limit;
    List<Entry> page = isLast ? found : found.subList(0, limit);
    return new AuditPage(
        page.stream().map(AuditController::shown).toList(),
        isLast ? null : cursorAt(page.getLast()));
  }

  @GetMapping(path = "/export", produces = "text/csv")
  @PlatformEndpoint(alsoTenants = true)
  @RequiresPermission(Permission.AUDIT_READ)
  ResponseEntity<byte[]> export(
      @RequestParam @Nullable String from,
      @RequestParam @Nullable String to,
      @RequestParam @Nullable String actor,
      @RequestParam @Nullable String action,
      @RequestParam @Nullable String objectId) {
    Filter filter = filter(from, to, actor, action, objectId);
    return ResponseEntity.ok()
        .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.attachment().filename("audit.csv").build().toString())
        .body(oneOfFew(() -> table(filter)));
  }

  private byte[] table(Filter filter) {
    List<Entry> found = entries.newest(filter, null, MOST_EXPORTED + 1);
    if (found.size() > MOST_EXPORTED) {
      throw Problems.refusal(
          HttpStatus.UNPROCESSABLE_CONTENT,
          "export-too-large",
          "These are more than 10,000 entries. Choose a shorter period or another filter.");
    }
    return Stream.concat(Stream.of(TITLES), found.stream().map(AuditController::line))
        .collect(joining("\r\n", BYTE_ORDER, "\r\n"))
        .getBytes(StandardCharsets.UTF_8);
  }

  @PostMapping("/verify")
  @PlatformEndpoint(alsoTenants = true)
  @RequiresPermission(Permission.AUDIT_READ)
  @OnlyReads
  Verdict verify(@RequestBody(required = false) @Nullable VerifyFrom wish) {
    long after = wish == null || wish.after() == null ? 0 : wish.after();
    if (after < 0) {
      throw Problems.invalid("/after", "after must be 0 or the next of the answer before");
    }
    Verdict verdict = oneOfFew(() -> entries.verify(after));
    if (verdict.firstBadSeq() != null) {
      broken.increment();
      LOG.atError()
          .addKeyValue("event", "audit.broken")
          .log("the chain does not fit from entry {} on", verdict.firstBadSeq());
    }
    return verdict;
  }

  private <T> T oneOfFew(Supplier<T> work) {
    if (!places.tryAcquire()) {
      throw Problems.refusal(
          HttpStatus.TOO_MANY_REQUESTS,
          "audit-busy",
          "Other entries are being verified or saved. Try again in a few seconds.");
    }
    try {
      return work.get();
    } finally {
      places.release();
    }
  }

  private static Filter filter(
      @Nullable String from,
      @Nullable String to,
      @Nullable String actor,
      @Nullable String action,
      @Nullable String objectId) {
    Instant begin = time("from", from, EARLIEST);
    Instant end = time("to", to, LATEST);
    if (!begin.isBefore(end)) {
      throw unusable("/from", "from must be earlier than to");
    }
    return new Filter(
        begin, end, wanted("actor", actor), wanted("action", action), wanted("objectId", objectId));
  }

  private static Instant time(String name, @Nullable String value, Instant standard) {
    if (value == null) {
      return standard;
    }
    try {
      Instant time = Instant.parse(value);
      return time.isBefore(EARLIEST) ? EARLIEST : time.isAfter(LATEST) ? LATEST : time;
    } catch (DateTimeException unreadable) {
      throw unusable("/" + name, name + " must be a time such as 2027-01-16T09:00:00Z");
    }
  }

  private static @Nullable String wanted(String name, @Nullable String value) {
    if (value == null || value.isEmpty()) {
      return null;
    }
    if (value.codePointCount(0, value.length()) > LONGEST_FILTER) {
      throw Problems.invalid("/" + name, name + " must have at most 200 characters");
    }
    if (value.indexOf('\0') >= 0) {
      throw unusable("/" + name, name + " has a character that no entry can have");
    }
    return value;
  }

  private static AuditEvent shown(Entry entry) {
    return new AuditEvent(
        entry.id(),
        entry.at(),
        entry.actorId(),
        entry.actorName(),
        entry.actorAddress(),
        entry.action(),
        entry.objectType(),
        entry.objectId(),
        entry.before(),
        entry.after(),
        entry.reason(),
        entry.traceId(),
        entry.seq());
  }

  private static String cursorAt(Entry entry) {
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString((entry.at() + " " + entry.id()).getBytes(StandardCharsets.US_ASCII));
  }

  private static @Nullable Place place(@Nullable String cursor) {
    if (cursor == null) {
      return null;
    }
    try {
      String[] parts =
          new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.US_ASCII).split(" ");
      if (parts.length == 2) {
        Instant at = Instant.parse(parts[0]);
        if (!at.isBefore(EARLIEST) && at.isBefore(LATEST)) {
          return new Place(at, UUID.fromString(parts[1]));
        }
      }
    } catch (IllegalArgumentException | DateTimeException unreadable) {
      throw noCursor();
    }
    throw noCursor();
  }

  private static RuntimeException noCursor() {
    return unusable("/cursor", "cursor must be the nextCursor of the page before");
  }

  private static RuntimeException unusable(String pointer, String detail) {
    return Problems.refusal(
        HttpStatus.UNPROCESSABLE_CONTENT,
        "validation",
        detail,
        List.of(new FieldError(pointer, detail)));
  }

  private static String line(Entry entry) {
    return Stream.of(
            entry.at(),
            Objects.requireNonNullElse(
                entry.actorName(), Objects.requireNonNullElse(entry.actorId(), "")),
            Objects.requireNonNullElse(entry.actorAddress(), ""),
            entry.action(),
            entry.objectType(),
            entry.objectId(),
            Objects.requireNonNullElse(entry.before(), ""),
            Objects.requireNonNullElse(entry.after(), ""),
            Objects.requireNonNullElse(entry.reason(), ""),
            Objects.requireNonNullElse(entry.traceId(), ""),
            entry.seq() == null ? "" : entry.seq())
        .map(value -> cell(value.toString()))
        .collect(joining(","));
  }

  private static String cell(String value) {
    boolean isFormula = !value.isEmpty() && FORMULA.indexOf(value.charAt(0)) >= 0;
    return '"' + (isFormula ? "'" : "") + value.replace("\"", "\"\"") + '"';
  }
}

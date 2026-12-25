package dev.faultline.platform.web;

import dev.faultline.platform.identity.PlatformEndpoint;
import dev.faultline.platform.identity.SignedInIsEnough;
import dev.faultline.platform.tenancy.TenantContext;
import java.net.URI;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Transactional
class NotesController {

  static final AtomicInteger SLOW_RUNS = new AtomicInteger();

  record Note(String text) {}

  record Stored(UUID id, String text, UUID tenant) {}

  private final JdbcClient database;

  NotesController(JdbcClient database) {
    this.database = database;
  }

  @SignedInIsEnough
  @PostMapping("/api/probe/v1/notes")
  ResponseEntity<Stored> add(@RequestBody Note note) throws InterruptedException {
    UUID id = UUID.randomUUID();
    insert(id, note);
    if (note.text().startsWith("slow")) {
      SLOW_RUNS.incrementAndGet();
      Thread.sleep(Duration.ofMillis(300));
    }
    if (note.text().startsWith("broken")) {
      throw new IllegalStateException("broken on purpose");
    }
    Stored stored = new Stored(id, note.text(), TenantContext.current().orElseThrow());
    if (note.text().startsWith("duplicate")) {
      try {
        insert(id, note);
      } catch (DuplicateKeyException known) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(stored);
      }
    }
    if (note.text().startsWith("declined")) {
      return ResponseEntity.status(HttpStatus.CONFLICT).body(stored);
    }
    return ResponseEntity.created(URI.create("/api/probe/v1/notes/" + id))
        .eTag(Versions.tag(1))
        .body(stored);
  }

  private void insert(UUID id, Note note) {
    database
        .sql("insert into probe_note (id, tenant_id, text) values (?, ?, ?)")
        .params(id, TenantContext.current().orElseThrow(), note.text())
        .update();
  }

  @PlatformEndpoint
  @SignedInIsEnough
  @PostMapping("/api/probe/v1/notices")
  ResponseEntity<Stored> ofThePlatform(@RequestBody Note note) throws InterruptedException {
    return add(note);
  }

  @LargestBody(mebibytes = 2)
  @SignedInIsEnough
  @PostMapping("/api/probe/v1/files")
  ResponseEntity<Integer> file(@RequestBody Note note) {
    return ResponseEntity.ok(note.text().length());
  }

  @SignedInIsEnough
  @PutMapping("/api/probe/v1/notes/{id}")
  ResponseEntity<Void> replace(
      @PathVariable UUID id, @RequestHeader("If-Match") String match, @RequestBody Note note) {
    return change(id, match, note);
  }

  @SignedInIsEnough
  @PatchMapping("/api/probe/v1/notes/{id}")
  ResponseEntity<Void> change(
      @PathVariable UUID id, @RequestHeader("If-Match") String match, @RequestBody Note note) {
    return database
        .sql(
            """
            update probe_note set text = ?, version = version + 1
             where id = ? and version = ?
            returning version
            """)
        .params(note.text(), id, Versions.wanted(match))
        .query(Integer.class)
        .optional()
        .map(version -> ResponseEntity.noContent().eTag(Versions.tag(version)).<Void>build())
        .orElseThrow(Versions::changedMeanwhile);
  }

  @SignedInIsEnough
  @DeleteMapping("/api/probe/v1/notes/{id}")
  void delete(@PathVariable UUID id) {}
}

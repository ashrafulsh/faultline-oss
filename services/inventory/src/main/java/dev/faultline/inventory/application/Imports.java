package dev.faultline.inventory.application;

import dev.faultline.inventory.application.ImportStore.Import;
import dev.faultline.inventory.application.ImportStore.Line;
import dev.faultline.inventory.application.ImportStore.Mode;
import dev.faultline.inventory.application.ImportStore.Next;
import dev.faultline.inventory.application.ImportStore.State;
import dev.faultline.inventory.application.ResourceStore.Known;
import dev.faultline.inventory.domain.Endpoint;
import dev.faultline.inventory.domain.ImportBatch;
import dev.faultline.inventory.domain.ImportBatch.Held;
import dev.faultline.inventory.domain.ImportBatch.Outcome;
import dev.faultline.inventory.domain.ImportFile;
import dev.faultline.inventory.domain.ImportRow;
import dev.faultline.platform.Uuid7;
import dev.faultline.platform.audit.Audit;
import dev.faultline.platform.audit.Caller;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.web.Problems;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class Imports {

  record Counts(String fileName, String sha256, int rows, int created, int updated, int same) {}

  private static final int BATCH = 500;
  private static final Duration REMEMBERED = Duration.ofDays(30);

  private final ImportStore store;
  private final ResourceStore resources;
  private final RelationStore relations;
  private final InventoryNews news;
  private final Audit audit;
  private final Clock clock;

  Imports(
      ImportStore store,
      ResourceStore resources,
      RelationStore relations,
      InventoryNews news,
      Audit audit,
      Clock clock) {
    this.store = store;
    this.resources = resources;
    this.relations = relations;
    this.news = news;
    this.audit = audit;
    this.clock = clock;
  }

  public Import begin(String fileName, String sha256, Mode mode, ImportFile file) {
    UUID tenant = TenantContext.current().orElseThrow();
    Instant now = now();
    Caller caller = Caller.current();
    Import begun =
        new Import(
            Uuid7.at(now),
            fileName,
            sha256,
            mode,
            State.WAITING,
            file.rows().size(),
            0,
            0,
            0,
            0,
            0,
            Objects.requireNonNull(caller.id()),
            caller.name(),
            now,
            now);
    store.add(tenant, begun, file.rows());
    news.importGoesOn(tenant, begun.id(), now);
    return begun;
  }

  @Transactional(readOnly = true)
  public Import get(UUID id) {
    return store
        .find(id)
        .orElseThrow(
            () ->
                Problems.refusal(
                    HttpStatus.NOT_FOUND, "import-not-found", "There is no import with this id."));
  }

  @Transactional(readOnly = true)
  public List<Line> lines(UUID id, @Nullable Outcome outcome, int afterRow, int most) {
    get(id);
    return store.lines(id, outcome, afterRow, most);
  }

  public Optional<Import> goOn(UUID id) {
    UUID tenant = TenantContext.current().orElseThrow();
    resources.lockTree(tenant);
    Next next = store.next(id, BATCH).orElse(null);
    if (next == null || next.file().state().isOver()) {
      return Optional.empty();
    }
    Import file = next.file();
    return Caller.onBehalfOf(
        file.createdBy(), file.createdByName(), () -> oneBatch(tenant, file, next.rows()));
  }

  private Optional<Import> oneBatch(UUID tenant, Import file, List<ImportRow> rows) {
    Instant now = now();
    ImportBatch batch = checked(file, rows, now);
    boolean isWritten = file.mode() == Mode.APPLY && !batch.hasErrors();
    boolean isLast = file.rowsDone() + rows.size() == file.rows();
    State state =
        file.mode() == Mode.APPLY && batch.hasErrors()
            ? State.STOPPED
            : isLast ? State.DONE : State.RUNNING;
    UUID unfinished = state.isOver() ? null : file.id();
    if (isWritten) {
      write(tenant, batch, unfinished, now);
    } else {
      news.network(tenant, List.of(), List.of(), List.of(), unfinished, now);
    }
    store.report(file.id(), batch.reports(), state, isWritten, now);
    if (!state.isOver()) {
      return Optional.empty();
    }
    Import done = store.find(file.id()).orElseThrow();
    if (file.mode() == Mode.APPLY) {
      audit.record(
          "inventory.imported",
          "import",
          file.id().toString(),
          null,
          new Counts(
              done.fileName(),
              done.sha256(),
              done.rows(),
              done.created(),
              done.updated(),
              done.same()),
          null);
    }
    return Optional.of(done);
  }

  private ImportBatch checked(Import file, List<ImportRow> rows, Instant now) {
    Set<String> dns = new HashSet<>();
    Set<String> serials = new HashSet<>();
    Set<Endpoint> endpoints = new HashSet<>();
    for (ImportRow row : rows) {
      dns.addAll(row.names());
      serials.add(row.serial());
      row.endpoint().filter(Endpoint::hasAddress).ifPresent(endpoints::add);
    }
    List<Held> standing = resources.standing(dns, serials, endpoints);
    ImportBatch batch = new ImportBatch(standing, () -> Uuid7.at(now), now);
    if (file.mode() == Mode.DRY_RUN) {
      standing.forEach(one -> dns.add(one.resource().place().dn()));
      batch.seenBefore(store.goodRows(file.id(), dns));
    }
    rows.forEach(batch::take);
    return batch;
  }

  private void write(UUID tenant, ImportBatch batch, @Nullable UUID unfinished, Instant now) {
    List<Known> changed = List.of();
    if (!batch.written().isEmpty()) {
      changed = resources.put(tenant, batch.written());
      resources.remember(changed.stream().map(known -> known.resource().id()).toList(), now);
    }
    if (!batch.gone().isEmpty()) {
      relations.exchange(tenant, batch.gone(), List.of(), now);
    }
    if (!batch.made().isEmpty()) {
      relations.exchange(tenant, List.of(), batch.made(), now);
    }
    news.network(tenant, changed, batch.gone(), batch.made(), unfinished, now);
  }

  public int forget(int most) {
    return store.forget(clock.instant().minus(REMEMBERED), most);
  }

  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS);
  }
}

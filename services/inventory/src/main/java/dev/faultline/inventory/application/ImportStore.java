package dev.faultline.inventory.application;

import dev.faultline.inventory.domain.ImportBatch.Outcome;
import dev.faultline.inventory.domain.ImportBatch.Report;
import dev.faultline.inventory.domain.ImportRow;
import dev.faultline.inventory.domain.RowFault;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

public interface ImportStore {

  enum Mode {
    DRY_RUN,
    APPLY
  }

  enum State {
    WAITING,
    RUNNING,
    DONE,
    STOPPED;

    boolean isOver() {
      return this == DONE || this == STOPPED;
    }
  }

  record Import(
      UUID id,
      String fileName,
      String sha256,
      Mode mode,
      State state,
      int rows,
      int rowsDone,
      int created,
      int updated,
      int same,
      int failed,
      String createdBy,
      @Nullable String createdByName,
      Instant createdAt,
      Instant movedAt) {}

  record Next(Import file, List<ImportRow> rows) {}

  record Line(int number, String dn, @Nullable Outcome outcome, @Nullable RowFault fault) {}

  void add(UUID tenant, Import file, List<ImportRow> rows);

  Optional<Import> find(UUID id);

  Optional<Next> next(UUID id, int most);

  List<ImportRow> goodRows(UUID id, Collection<String> dns);

  void report(UUID id, List<Report> reports, State state, boolean isWritten, Instant now);

  List<Line> lines(UUID id, @Nullable Outcome outcome, int afterRow, int most);

  int forget(Instant before, int most);
}

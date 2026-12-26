package dev.faultline.inventory.adapter.in.web;

import dev.faultline.inventory.adapter.in.web.generated.ImportFault;
import dev.faultline.inventory.adapter.in.web.generated.ImportLine;
import dev.faultline.inventory.adapter.in.web.generated.ImportLinePage;
import dev.faultline.inventory.adapter.in.web.generated.ImportMode;
import dev.faultline.inventory.adapter.in.web.generated.ImportOutcome;
import dev.faultline.inventory.adapter.in.web.generated.ImportProgress;
import dev.faultline.inventory.adapter.in.web.generated.ImportState;
import dev.faultline.inventory.adapter.in.web.generated.ImportsApi;
import dev.faultline.inventory.application.ImportStore.Import;
import dev.faultline.inventory.application.ImportStore.Line;
import dev.faultline.inventory.application.ImportStore.Mode;
import dev.faultline.inventory.application.ImportStore.State;
import dev.faultline.inventory.application.Imports;
import dev.faultline.inventory.domain.ImportBatch.Outcome;
import dev.faultline.inventory.domain.ImportFile;
import dev.faultline.inventory.domain.UnreadableFile;
import dev.faultline.platform.identity.Permission;
import dev.faultline.platform.identity.RequiresPermission;
import dev.faultline.platform.web.LargestBody;
import dev.faultline.platform.web.Pages;
import dev.faultline.platform.web.Problems;
import dev.faultline.platform.web.Problems.FieldError;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ImportController implements ImportsApi {

  private static final Pattern FILE_NAME = Pattern.compile("[^\\p{Cntrl}\\p{Cs}/\\\\]{1,200}");
  private static final Duration QUIET = Duration.ofMinutes(15);

  private final Imports imports;
  private final Clock clock;

  ImportController(Imports imports, Clock clock) {
    this.imports = imports;
    this.clock = clock;
  }

  @Override
  @RequiresPermission(Permission.INVENTORY_WRITE)
  @LargestBody(mebibytes = 10)
  public ResponseEntity<ImportProgress> startImport(
      String idempotencyKey, String fileName, @Nullable String mode, @Nullable Resource body) {
    if (!FILE_NAME.matcher(fileName).matches()) {
      throw Problems.invalid("/fileName", "must have 1 to 200 characters without / and \\");
    }
    ImportMode wanted = ResourceFields.oneOf(ImportMode.class, "/mode", mode);
    byte[] content = contentOf(body);
    Import begun =
        imports.begin(fileName, sha256(content), Mode.valueOf(wanted.name()), read(content));
    return ResponseEntity.status(HttpStatus.ACCEPTED)
        .location(URI.create("/api/inventory/v1/imports/" + begun.id()))
        .body(shown(begun));
  }

  private static byte[] contentOf(@Nullable Resource body) {
    try {
      return body == null ? new byte[0] : body.getContentAsByteArray();
    } catch (IOException broken) {
      throw new UncheckedIOException(broken);
    }
  }

  private static ImportFile read(byte[] content) {
    try {
      return ImportFile.of(content);
    } catch (UnreadableFile refused) {
      String reason = String.valueOf(refused.getMessage());
      throw Problems.refusal(
          HttpStatus.UNPROCESSABLE_CONTENT,
          "unreadable-file",
          reason,
          List.of(new FieldError("", reason)));
    }
  }

  private static String sha256(byte[] content) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    } catch (NoSuchAlgorithmException missing) {
      throw new IllegalStateException(missing);
    }
  }

  @Override
  @RequiresPermission(Permission.INVENTORY_WRITE)
  public ResponseEntity<ImportProgress> getImport(UUID id) {
    return ResponseEntity.ok(shown(imports.get(id)));
  }

  @Override
  @RequiresPermission(Permission.INVENTORY_WRITE)
  public ResponseEntity<ImportLinePage> listImportRows(
      UUID id, @Nullable String outcome, Integer limit, @Nullable String cursor) {
    Pages<Line> page =
        Pages.of(
            imports.lines(
                id,
                outcome == null ? null : ResourceFields.oneOf(Outcome.class, "/outcome", outcome),
                Pages.after(cursor, 0, Integer::parseInt),
                Pages.oneMoreThan(limit)),
            limit,
            last -> Integer.toString(last.number()));
    return ResponseEntity.ok(
        new ImportLinePage(
            page.items().stream().map(ImportController::shown).toList(), page.nextCursor()));
  }

  private static ImportLine shown(Line line) {
    return new ImportLine(
        line.number(),
        line.dn(),
        line.outcome() == null ? null : ImportOutcome.valueOf(line.outcome().name()),
        line.fault() == null
            ? null
            : new ImportFault(line.fault().code(), line.fault().column(), line.fault().detail()));
  }

  private ImportProgress shown(Import file) {
    boolean isMoving = file.state() == State.WAITING || file.state() == State.RUNNING;
    boolean isStuck = isMoving && file.movedAt().plus(QUIET).isBefore(clock.instant());
    return new ImportProgress(
        file.id(),
        file.fileName(),
        ImportMode.valueOf(file.mode().name()),
        isStuck ? ImportState.STUCK : ImportState.valueOf(file.state().name()),
        file.rows(),
        file.rowsDone(),
        file.created(),
        file.updated(),
        file.same(),
        file.failed(),
        file.createdAt());
  }
}

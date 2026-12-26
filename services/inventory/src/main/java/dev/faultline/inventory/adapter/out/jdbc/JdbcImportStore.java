package dev.faultline.inventory.adapter.out.jdbc;

import dev.faultline.inventory.application.ImportStore;
import dev.faultline.inventory.domain.ImportBatch.Outcome;
import dev.faultline.inventory.domain.ImportBatch.Report;
import dev.faultline.inventory.domain.ImportRow;
import dev.faultline.inventory.domain.RowFault;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Repository
@Transactional
class JdbcImportStore implements ImportStore {

  private static final TypeReference<Map<String, String>> CELLS = new TypeReference<>() {};

  private final JdbcClient database;
  private final JsonMapper json;

  JdbcImportStore(JdbcClient database, JsonMapper json) {
    this.database = database;
    this.json = json;
  }

  @Override
  public void add(UUID tenant, Import file, List<ImportRow> rows) {
    database
        .sql(
            """
            with file as (
              insert into import_batch
                (id, tenant_id, file_name, sha256, mode, state, row_count, created_by,
                 created_by_name, created_at, moved_at)
              values (:id, :tenant, :file, :sha256, :mode, :state, :rows, :person, :name, :now, :now)
              returning id, tenant_id)
            insert into import_row
              (tenant_id, import_id, row_number, dn, cells, code, fault_column, detail)
            select f.tenant_id, f.id, r.*
              from file f
             cross join unnest(:numbers::int[], :dns::text[], :cells::jsonb[], :codes::text[],
                               :columns::text[], :details::text[]) as r
            """)
        .param("id", file.id())
        .param("tenant", tenant)
        .param("file", file.fileName())
        .param("sha256", file.sha256())
        .param("mode", file.mode().name())
        .param("state", file.state().name())
        .param("rows", file.rows())
        .param("person", file.createdBy())
        .param("name", file.createdByName())
        .param("now", Timestamp.from(file.createdAt()))
        .param("numbers", rows.stream().map(ImportRow::number).toArray(Integer[]::new))
        .param("dns", texts(rows, ImportRow::dn))
        .param("cells", texts(rows, row -> json.writeValueAsString(row.cells())))
        .param("codes", faults(rows, ImportRow::fault, RowFault::code))
        .param("columns", faults(rows, ImportRow::fault, RowFault::column))
        .param("details", faults(rows, ImportRow::fault, RowFault::detail))
        .update();
  }

  private static <T> @Nullable String[] texts(List<T> rows, Function<T, @Nullable String> text) {
    return rows.stream().map(text).toArray(String[]::new);
  }

  private static <T> @Nullable String[] faults(
      List<T> rows, Function<T, @Nullable RowFault> fault, Function<RowFault, String> part) {
    return texts(
        rows,
        row -> {
          RowFault found = fault.apply(row);
          return found == null ? null : part.apply(found);
        });
  }

  @Override
  public Optional<Import> find(UUID id) {
    return database
        .sql("select b.* from import_batch b where b.id = ?")
        .param(id)
        .query(JdbcImportStore::file)
        .optional();
  }

  @Override
  public Optional<Next> next(UUID id, int most) {
    List<Import> files = new ArrayList<>(1);
    List<ImportRow> rows =
        database
            .sql(
                """
                select b.*, r.row_number, r.cells, r.code, r.fault_column, r.detail
                  from import_batch b
                  join import_row r on r.import_id = b.id and r.row_number > b.last_row
                 where b.id = ?
                 order by r.row_number
                 limit ?
                """)
            .params(id, most)
            .query(
                (row, number) -> {
                  if (files.isEmpty()) {
                    files.add(file(row, number));
                  }
                  return row(row, number);
                })
            .list();
    return files.stream().findFirst().map(file -> new Next(file, rows));
  }

  @Override
  public List<ImportRow> goodRows(UUID id, Collection<String> dns) {
    return database
        .sql(
            """
            select r.row_number, r.cells, r.code, r.fault_column, r.detail
              from import_row r
             where r.import_id = :id and r.outcome in ('CREATE', 'UPDATE', 'SAME')
               and r.dn = any(:dns)
            """)
        .param("id", id)
        .param("dns", dns.toArray(String[]::new))
        .query(this::row)
        .list();
  }

  @Override
  public void report(UUID id, List<Report> reports, State state, boolean isWritten, Instant now) {
    Map<Outcome, Integer> sums = new EnumMap<>(Outcome.class);
    reports.forEach(one -> sums.merge(one.outcome(), 1, Integer::sum));
    boolean counts = isWritten || state != State.STOPPED;
    database
        .sql(
            """
            with told as (
              update import_row r
                 set outcome = n.outcome, code = n.code, fault_column = n.fault_column,
                     detail = n.detail
                from unnest(:numbers::int[], :outcomes::text[], :codes::text[], :columns::text[],
                            :details::text[]) as n (row_number, outcome, code, fault_column, detail)
               where r.import_id = :id and r.row_number = n.row_number
                 and r.row_number between :first and :last)
            update import_batch
               set state = :state, rows_done = rows_done + :done, last_row = :last,
                   created = created + :created, updated = updated + :updated, same = same + :same,
                   failed = failed + :failed, moved_at = :now
             where id = :id
            """)
        .param("id", id)
        .param("numbers", reports.stream().map(Report::number).toArray(Integer[]::new))
        .param(
            "outcomes",
            texts(
                reports,
                one -> counts || one.outcome() == Outcome.ERROR ? one.outcome().name() : null))
        .param("codes", faults(reports, Report::fault, RowFault::code))
        .param("columns", faults(reports, Report::fault, RowFault::column))
        .param("details", faults(reports, Report::fault, RowFault::detail))
        .param("state", state.name())
        .param("done", counts ? reports.size() : 0)
        .param("first", reports.getFirst().number())
        .param("last", reports.getLast().number())
        .param("created", counts ? sums.getOrDefault(Outcome.CREATE, 0) : 0)
        .param("updated", counts ? sums.getOrDefault(Outcome.UPDATE, 0) : 0)
        .param("same", counts ? sums.getOrDefault(Outcome.SAME, 0) : 0)
        .param("failed", sums.getOrDefault(Outcome.ERROR, 0))
        .param("now", Timestamp.from(now))
        .update();
  }

  @Override
  public List<Line> lines(UUID id, @Nullable Outcome outcome, int afterRow, int most) {
    return database
        .sql(
            """
            select r.row_number, r.dn, r.outcome, r.code, r.fault_column, r.detail
              from import_row r
             where r.import_id = :id and r.row_number > :after
               and (:outcome::text is null or r.outcome = :outcome)
             order by r.row_number
             limit :most
            """)
        .param("id", id)
        .param("after", afterRow)
        .param("outcome", outcome == null ? null : outcome.name())
        .param("most", most)
        .query(
            (row, number) -> {
              String word = row.getString("outcome");
              return new Line(
                  row.getInt("row_number"),
                  row.getString("dn"),
                  word == null ? null : Outcome.valueOf(word),
                  word == null ? null : fault(row));
            })
        .list();
  }

  @Override
  public int forget(Instant before, int most) {
    return database
        .sql(
            """
            delete from import_batch
             where id in (select id from import_batch where created_at < ? order by created_at limit ?)
            """)
        .params(Timestamp.from(before), most)
        .update();
  }

  private ImportRow row(ResultSet row, int number) throws SQLException {
    return new ImportRow(
        row.getInt("row_number"), json.readValue(row.getString("cells"), CELLS), fault(row));
  }

  private static @Nullable RowFault fault(ResultSet row) throws SQLException {
    String code = row.getString("code");
    return code == null
        ? null
        : new RowFault(code, row.getString("fault_column"), row.getString("detail"));
  }

  private static Import file(ResultSet row, int number) throws SQLException {
    return new Import(
        row.getObject("id", UUID.class),
        row.getString("file_name"),
        row.getString("sha256"),
        Mode.valueOf(row.getString("mode")),
        State.valueOf(row.getString("state")),
        row.getInt("row_count"),
        row.getInt("rows_done"),
        row.getInt("created"),
        row.getInt("updated"),
        row.getInt("same"),
        row.getInt("failed"),
        row.getString("created_by"),
        row.getString("created_by_name"),
        row.getTimestamp("created_at").toInstant(),
        row.getTimestamp("moved_at").toInstant());
  }
}

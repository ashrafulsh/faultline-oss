package dev.faultline.spikes;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

final class MetricStoreSpike {

  private static final String OUR_TENANT = "11111111-1111-7111-8111-111111111111";
  private static final String OTHER_TENANT = "22222222-2222-7222-8222-222222222222";
  private static final String REFUSED = "42501";
  private static final Instant FIRST_NEW_PERIOD = Instant.parse("2027-01-04T18:00:00Z");
  private static final Duration PERIOD = Duration.ofMinutes(15);
  private static final long STORED_BEFORE = 20_160_000;
  private static final int CLIENTS = 4;
  private static final int SERIES_PER_CLIENT = 18_000;
  private static final int ROWS_PER_STATEMENT = 2_000;
  private static final int EVERY_NTH_BATCH_COMES_AGAIN = 20;
  private static final int ENOUGH_PER_SECOND = 20_000;
  private static final Duration WARM_UP = Duration.ofSeconds(30);

  private static final String INSERT =
      """
      insert into metric_sample (tenant_id, series_id, ts, value, quality, rev)
      select ?::uuid, series, ts, value, quality, rev
        from unnest(?::bigint[], ?::timestamptz[], ?::float8[], ?::smallint[], ?::int[])
             as sample (series, ts, value, quality, rev)
      on conflict (series_id, ts) do update
         set value = excluded.value, quality = excluded.quality, rev = excluded.rev
       where excluded.rev >= metric_sample.rev
      """;

  private final String address = System.getenv("POSTGRES_ADDRESS");
  private final String appPassword = System.getenv("APP_PASSWORD");
  private final List<Writer> writers = new ArrayList<>();
  private final Duration length;

  private MetricStoreSpike(Duration length) {
    this.length = length;
  }

  static void run(Duration length) throws Exception {
    new MetricStoreSpike(length).run();
  }

  private void run() throws Exception {
    prepare();
    String refusals = checkRefusals();
    try (ExecutorService threads = Executors.newFixedThreadPool(CLIENTS)) {
      for (int client = 0; client < CLIENTS; client++) {
        writers.add(new Writer(application(), 1 + client * SERIES_PER_CLIENT));
      }
      write(threads, WARM_UP);
      for (int run = 1; run <= 3; run++) {
        long perSecond = write(threads, length);
        Stored stored = stored();
        long expectedRows =
            STORED_BEFORE + writers.stream().mapToLong(writer -> writer.distinctRows).sum();
        double expectedSum = writers.stream().mapToDouble(writer -> writer.sum).sum();
        new Report("S1")
            .value("run", run)
            .value("seconds", length.toSeconds())
            .expect("rowsPerSecond", perSecond, perSecond >= ENOUGH_PER_SECOND)
            .expect("rowsStored", stored.rows(), stored.rows() == expectedRows)
            .expect("sumsAgree", stored.sum() == expectedSum, stored.sum() == expectedSum)
            .expect("refusals", refusals, refusals.equals("14 of 14 partitions, other tenant"))
            .print();
      }
    }
  }

  private void prepare() throws IOException, SQLException {
    long started = System.nanoTime();
    try (InputStream script = MetricStoreSpike.class.getResourceAsStream("/metric-store.sql");
        Connection owner = superuser();
        Statement statement = owner.createStatement()) {
      statement.execute(
          new String(script.readAllBytes(), UTF_8).replace("${APP_PASSWORD}", appPassword));
      statement.execute("vacuum analyze metric_sample");
      statement.execute("checkpoint");
    }
    System.err.printf("prepared in %d s%n", (System.nanoTime() - started) / 1_000_000_000);
  }

  private String checkRefusals() throws SQLException {
    List<String> partitions = new ArrayList<>();
    try (Connection owner = superuser();
        Statement statement = owner.createStatement();
        ResultSet names =
            statement.executeQuery(
                "select inhrelid::regclass::text from pg_inherits"
                    + " where inhparent = 'metric_sample'::regclass")) {
      while (names.next()) {
        partitions.add(names.getString(1));
      }
    }
    try (Connection app = application()) {
      long refused =
          partitions.stream().filter(name -> isRefused(app, "select 1 from " + name)).count();
      boolean seesNothing = countWithoutTenant(app) == 0;
      boolean otherTenantRefused = isRefused(app, insertForAnotherTenant());
      return refused
          + " of "
          + partitions.size()
          + " partitions"
          + (seesNothing && otherTenantRefused ? ", other tenant" : "");
    }
  }

  private static String insertForAnotherTenant() {
    return "select set_config('app.tenant_id', '"
        + OUR_TENANT
        + "', false); insert into metric_sample values ('"
        + OTHER_TENANT
        + "', 1, '2027-01-10T00:00:00Z', 1, 0, 0)";
  }

  private static long countWithoutTenant(Connection app) throws SQLException {
    try (Statement statement = app.createStatement();
        ResultSet count = statement.executeQuery("select count(*) from metric_sample")) {
      count.next();
      return count.getLong(1);
    }
  }

  private static boolean isRefused(Connection app, String sql) {
    try (Statement statement = app.createStatement()) {
      statement.execute(sql);
      while (statement.getMoreResults() || statement.getUpdateCount() != -1) {
        continue;
      }
      return false;
    } catch (SQLException refusal) {
      return REFUSED.equals(refusal.getSQLState());
    }
  }

  private long write(ExecutorService threads, Duration time) throws Exception {
    long started = System.nanoTime();
    long end = started + time.toNanos();
    List<Callable<Long>> work =
        writers.stream().<Callable<Long>>map(writer -> () -> writer.writeUntil(end)).toList();
    long rows = 0;
    for (Future<Long> written : threads.invokeAll(work)) {
      rows += written.get();
    }
    return rows * 1_000_000_000 / (System.nanoTime() - started);
  }

  private record Stored(long rows, double sum) {}

  private Stored stored() throws SQLException {
    try (Connection owner = superuser();
        PreparedStatement statement =
            owner.prepareStatement(
                "select count(*), sum(value) filter (where ts >= ?) from metric_sample")) {
      statement.setObject(1, FIRST_NEW_PERIOD.atOffset(ZoneOffset.UTC));
      try (ResultSet total = statement.executeQuery()) {
        total.next();
        return new Stored(total.getLong(1), total.getDouble(2));
      }
    }
  }

  private Connection superuser() throws SQLException {
    return DriverManager.getConnection(
        "jdbc:postgresql://" + address + "/fl_spike",
        "postgres",
        System.getenv("POSTGRES_PASSWORD"));
  }

  private Connection application() throws SQLException {
    return DriverManager.getConnection(
        "jdbc:postgresql://" + address + "/fl_spike", "spike_app", appPassword);
  }

  private static final class Writer {

    private final Connection connection;
    private final long firstSeries;
    private int period;
    private int offset;
    private long batches;
    private long distinctRows;
    private double sum;

    Writer(Connection connection, long firstSeries) throws SQLException {
      this.connection = connection;
      this.firstSeries = firstSeries;
      connection.setAutoCommit(false);
    }

    long writeUntil(long end) throws SQLException {
      long rows = 0;
      while (System.nanoTime() < end) {
        Long[] series =
            IntStream.range(0, ROWS_PER_STATEMENT)
                .mapToObj(row -> firstSeries + offset + row)
                .toArray(Long[]::new);
        insert(series, 0);
        rows += ROWS_PER_STATEMENT;
        distinctRows += ROWS_PER_STATEMENT;
        sum += Arrays.stream(series).mapToDouble(this::valueOf).sum();
        if (++batches % EVERY_NTH_BATCH_COMES_AGAIN == 0) {
          insert(series, 1);
        }
        offset += ROWS_PER_STATEMENT;
        if (offset == SERIES_PER_CLIENT) {
          offset = 0;
          period++;
        }
      }
      return rows;
    }

    private double valueOf(long series) {
      return (series * 31 + period) % 1_000;
    }

    private void insert(Long[] series, int revision) throws SQLException {
      try (PreparedStatement tenant =
              connection.prepareStatement("select set_config('app.tenant_id', ?, true)");
          PreparedStatement samples = connection.prepareStatement(INSERT)) {
        tenant.setString(1, OUR_TENANT);
        tenant.execute();
        String moment = FIRST_NEW_PERIOD.plus(PERIOD.multipliedBy(period)).toString();
        samples.setString(1, OUR_TENANT);
        samples.setObject(2, series);
        samples.setObject(3, filled(new String[series.length], moment));
        samples.setObject(4, Arrays.stream(series).map(this::valueOf).toArray(Double[]::new));
        samples.setObject(5, filled(new Integer[series.length], 0));
        samples.setObject(6, filled(new Integer[series.length], revision));
        samples.executeUpdate();
        connection.commit();
      }
    }

    private static <T> T[] filled(T[] column, T value) {
      Arrays.fill(column, value);
      return column;
    }
  }
}

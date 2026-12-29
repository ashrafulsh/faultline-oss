package dev.faultline.intake.adapter.out.jdbc;

import dev.faultline.intake.application.AccountStore;
import dev.faultline.intake.application.SpoolPosition;
import dev.faultline.intake.domain.AccountMinute;
import dev.faultline.intake.domain.Loss;
import dev.faultline.intake.domain.SocketLoss;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.ToLongFunction;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.IncorrectUpdateSemanticsDataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(transactionManager = "platformTransactions")
class JdbcAccountStore implements AccountStore {

  private final JdbcClient database;

  JdbcAccountStore(@Qualifier("platformDatabase") DataSource database) {
    this.database = JdbcClient.create(database);
  }

  @Override
  public void add(Entry entry) {
    addMinutes(entry.run(), entry.minutes());
    addLosses(entry.losses());
    addSocketLosses(entry.socketLosses());
    if (!entry.positions().isEmpty()) {
      move(entry.run(), entry.positions());
    }
    database
        .sql("update intake_run set last_flush_at = ?, safe_until = ? where id = ?")
        .param(Timestamp.from(entry.at()))
        .param(Timestamp.from(entry.safeUntil()))
        .param(entry.run())
        .update();
  }

  private void addMinutes(UUID run, Collection<AccountMinute> minutes) {
    database
        .sql(
            """
            insert into intake_account_minute as kept
              (source_id, minute, tenant_id, received, published, folded, spooled, rejected, dropped,
               gap)
            select more.*,
                   exists (select from intake_run
                            where id = ? and more.minute between date_trunc('minute', gap_from)
                                                             and listening_at)
              from unnest(?::uuid[], ?::timestamptz[], ?::uuid[], ?::bigint[], ?::bigint[],
                          ?::bigint[], ?::bigint[], ?::bigint[], ?::bigint[])
                     as more (source_id, minute, tenant_id, received, published, folded, spooled,
                              rejected, dropped)
            on conflict (source_id, minute) do update
               set received = kept.received + excluded.received,
                   published = kept.published + excluded.published,
                   folded = kept.folded + excluded.folded,
                   spooled = kept.spooled + excluded.spooled,
                   rejected = kept.rejected + excluded.rejected,
                   dropped = kept.dropped + excluded.dropped,
                   gap = kept.gap or excluded.gap
            """)
        .param(run)
        .param(ids(minutes, AccountMinute::source))
        .param(texts(minutes, AccountMinute::minute))
        .param(ids(minutes, AccountMinute::tenant))
        .param(numbers(minutes, AccountMinute::received))
        .param(numbers(minutes, AccountMinute::published))
        .param(numbers(minutes, AccountMinute::folded))
        .param(numbers(minutes, AccountMinute::spooled))
        .param(numbers(minutes, AccountMinute::rejected))
        .param(numbers(minutes, AccountMinute::dropped))
        .update();
  }

  private void addLosses(Collection<Loss> losses) {
    database
        .sql(
            """
            insert into loss_record as kept
              (tenant_id, source_id, element_id, minute, reason, from_at, to_at, count)
            select * from unnest(?::uuid[], ?::uuid[], ?::uuid[], ?::timestamptz[], ?::text[],
                                 ?::timestamptz[], ?::timestamptz[], ?::bigint[])
            on conflict (tenant_id, source_id, minute, reason) where source_id is not null
            do update set from_at = least(kept.from_at, excluded.from_at),
                          to_at = greatest(kept.to_at, excluded.to_at),
                          count = kept.count + excluded.count,
                          element_id = coalesce(excluded.element_id, kept.element_id),
                          changed_at = now(), announced_at = null
            """)
        .param(ids(losses, Loss::tenant))
        .param(ids(losses, Loss::source))
        .param(ids(losses, Loss::element))
        .param(texts(losses, Loss::minute))
        .param(texts(losses, Loss::reason))
        .param(texts(losses, Loss::from))
        .param(texts(losses, Loss::to))
        .param(numbers(losses, Loss::count))
        .update();
  }

  private void addSocketLosses(Collection<SocketLoss> losses) {
    if (losses.isEmpty()) {
      return;
    }
    database
        .sql(
            """
            insert into loss_record as kept (tenant_id, minute, from_at, to_at, reason)
            select tenant_id, more.minute, more.from_at, more.to_at, 'SOCKET_DROP'
              from tenant_ref cross join unnest(?::timestamptz[], ?::timestamptz[],
                                                ?::timestamptz[]) as more (minute, from_at, to_at)
             where status = 'ACTIVE'
            on conflict (tenant_id, minute) where reason = 'SOCKET_DROP' and source_id is null
            do update set from_at = least(kept.from_at, excluded.from_at),
                          to_at = greatest(kept.to_at, excluded.to_at), changed_at = now()
            """)
        .param(texts(losses, SocketLoss::minute))
        .param(texts(losses, SocketLoss::from))
        .param(texts(losses, SocketLoss::to))
        .update();
  }

  private void move(UUID run, Map<String, SpoolPosition> positions) {
    int moved =
        database
            .sql(
                """
                insert into spool_position (instance, lane, file, position)
                select instance, lane, file, position
                  from intake_run cross join unnest(?::text[], ?::bigint[], ?::bigint[])
                         as more (lane, file, position)
                 where id = ?
                on conflict (instance, lane) do update
                   set file = excluded.file, position = excluded.position, updated_at = now()
                """)
            .param(texts(positions.keySet(), lane -> lane))
            .param(numbers(positions.values(), SpoolPosition::file))
            .param(numbers(positions.values(), SpoolPosition::offset))
            .param(run)
            .update();
    if (moved != positions.size()) {
      throw new IncorrectUpdateSemanticsDataAccessException("run " + run + " has not begun");
    }
  }

  @Override
  public void removeBefore(Instant oldest) {
    Timestamp end = Timestamp.from(oldest);
    database.sql("delete from intake_account_minute where minute < ?").param(end).update();
    database.sql("delete from loss_record where to_at < ?").param(end).update();
    database.sql("delete from intake_run where last_flush_at < ?").param(end).update();
  }

  private static <T> UUID[] ids(Collection<T> all, Function<T, UUID> id) {
    return all.stream().map(id).toArray(UUID[]::new);
  }

  private static <T> String[] texts(Collection<T> all, Function<T, Object> value) {
    return all.stream().map(value).map(Object::toString).toArray(String[]::new);
  }

  private static <T> Long[] numbers(Collection<T> all, ToLongFunction<T> number) {
    return all.stream().mapToLong(number).boxed().toArray(Long[]::new);
  }
}

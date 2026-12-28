package dev.faultline.intake.adapter.out.jdbc;

import dev.faultline.intake.application.AccountStore;
import dev.faultline.intake.domain.AccountMinute;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.ToLongFunction;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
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
  public void add(Collection<AccountMinute> minutes) {
    database
        .sql(
            """
            insert into intake_account_minute as kept
              (source_id, minute, tenant_id, received, published, folded, spooled, rejected, dropped)
            select * from unnest(?::uuid[], ?::timestamptz[], ?::uuid[], ?::bigint[], ?::bigint[],
                                 ?::bigint[], ?::bigint[], ?::bigint[], ?::bigint[])
            on conflict (source_id, minute) do update
               set received = kept.received + excluded.received,
                   published = kept.published + excluded.published,
                   folded = kept.folded + excluded.folded,
                   spooled = kept.spooled + excluded.spooled,
                   rejected = kept.rejected + excluded.rejected,
                   dropped = kept.dropped + excluded.dropped
            """)
        .param(ids(minutes, AccountMinute::source))
        .param(minutes.stream().map(one -> one.minute().toString()).toArray(String[]::new))
        .param(ids(minutes, AccountMinute::tenant))
        .param(numbers(minutes, AccountMinute::received))
        .param(numbers(minutes, AccountMinute::published))
        .param(numbers(minutes, AccountMinute::folded))
        .param(numbers(minutes, AccountMinute::spooled))
        .param(numbers(minutes, AccountMinute::rejected))
        .param(numbers(minutes, AccountMinute::dropped))
        .update();
  }

  @Override
  public void removeBefore(Instant oldest) {
    database
        .sql("delete from intake_account_minute where minute < ?")
        .param(Timestamp.from(oldest))
        .update();
  }

  private static UUID[] ids(Collection<AccountMinute> minutes, Function<AccountMinute, UUID> id) {
    return minutes.stream().map(id).toArray(UUID[]::new);
  }

  private static Long[] numbers(
      Collection<AccountMinute> minutes, ToLongFunction<AccountMinute> number) {
    return minutes.stream().mapToLong(number).boxed().toArray(Long[]::new);
  }
}

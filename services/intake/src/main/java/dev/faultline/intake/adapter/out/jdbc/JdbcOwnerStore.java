package dev.faultline.intake.adapter.out.jdbc;

import dev.faultline.intake.application.OwnerStore;
import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.EngineOwner;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(transactionManager = "platformTransactions", readOnly = true)
class JdbcOwnerStore implements OwnerStore {

  private final JdbcClient database;

  JdbcOwnerStore(@Qualifier("platformDatabase") DataSource database) {
    this.database = JdbcClient.create(database);
  }

  @Override
  public Optional<EngineOwner> find(EngineId engine) {
    return database
        .sql(
            """
            select tenant_id, source_id, created_at, first_authenticated_at
              from engine_owner where engine_id = ?
            """)
        .param(engine.bytes())
        .query(
            (row, number) ->
                new EngineOwner(
                    engine,
                    row.getObject("tenant_id", UUID.class),
                    row.getObject("source_id", UUID.class),
                    Rows.moment(row, "created_at"),
                    Rows.momentOrNull(row, "first_authenticated_at")))
        .optional();
  }
}

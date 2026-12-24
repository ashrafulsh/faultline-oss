package dev.faultline.fixture.adapter.out;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Transactional
public class RowsInATransaction {

  private final JdbcClient database;

  public RowsInATransaction(JdbcClient database) {
    this.database = database;
  }

  public int rows() {
    return database.sql("select 1").update();
  }
}

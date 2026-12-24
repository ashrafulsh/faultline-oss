package dev.faultline.fixture.adapter.out;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class RowsWithoutATransaction {

  private final JdbcClient database;

  public RowsWithoutATransaction(JdbcClient database) {
    this.database = database;
  }

  public int rows() {
    return database.sql("select 1").update();
  }
}

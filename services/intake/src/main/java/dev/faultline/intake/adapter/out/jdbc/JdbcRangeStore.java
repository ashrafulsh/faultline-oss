package dev.faultline.intake.adapter.out.jdbc;

import dev.faultline.intake.application.RangeStore;
import dev.faultline.intake.domain.AddressRange;
import dev.faultline.platform.web.Problems;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional
class JdbcRangeStore implements RangeStore {

  private final JdbcClient database;

  JdbcRangeStore(JdbcClient database) {
    this.database = database;
  }

  @Override
  public void lock(UUID tenant) {
    database
        .sql("select tenant_id from tenant_ref where tenant_id = ? for update")
        .param(tenant)
        .query(UUID.class)
        .single();
  }

  @Override
  public List<AddressRange> all() {
    return database
        .sql(
            """
            select host(cidr) || '/' || masklen(cidr) from tenant_source_range order by cidr limit 64
            """)
        .query(String.class)
        .stream()
        .map(range -> AddressRange.of(range).orElseThrow())
        .toList();
  }

  @Override
  public void replace(UUID tenant, Collection<AddressRange> ranges) {
    String[] wanted = ranges.stream().map(AddressRange::toString).toArray(String[]::new);
    database
        .sql("delete from tenant_source_range where cidr <> all (?::inet[])")
        .param(wanted)
        .update();
    try {
      database
          .sql(
              """
              insert into tenant_source_range (tenant_id, cidr)
              select ?, range from unnest(?::inet[]) as range
               where range not in (select cidr from tenant_source_range)
              """)
          .params(tenant, wanted)
          .update();
    } catch (DataIntegrityViolationException refused) {
      if (!String.valueOf(refused.getMessage()).contains("tenant_source_range_overlap")) {
        throw refused;
      }
      throw Problems.refusal(
          HttpStatus.CONFLICT, "range-taken", "Another operator has a part of these addresses.");
    }
  }
}

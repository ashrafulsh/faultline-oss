class Bad {

  private final JdbcClient database;
  private final JdbcTemplate template;

  List<Alarm> badList() {
    return database.sql("select id, text from alarm order by id").query(Alarm.class).list();
  }

  Set<Alarm> badListWithParameters(UUID site) {
    return database
        .sql("select id, text from alarm where site_id = ? order by id")
        .param(site)
        .query(Alarm.class)
        .set();
  }

  List<String> badTemplate() {
    return template.queryForList("select text from alarm", String.class);
  }

  List<Alarm> badMapper(RowMapper<Alarm> mapper) {
    return template.query("select id, text from alarm", mapper);
  }

  List<Alarm> badSubquery() {
    return database
        .sql("select id, text from alarm where site_id in (select id from site)")
        .query(Alarm.class)
        .list();
  }
}

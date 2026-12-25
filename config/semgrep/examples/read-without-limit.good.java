class Good {

  private final JdbcClient database;

  List<Alarm> goodPage(UUID after) {
    return database
        .sql("select id, text from alarm where id > ? order by id limit ?")
        .params(after, 50)
        .query(Alarm.class)
        .list();
  }

  List<Alarm> goodNamedIds(UUID[] alarms) {
    return database
        .sql("select id, text from alarm where id = any(?)")
        .param(alarms)
        .query(Alarm.class)
        .list();
  }

  List<UUID> goodAsManyAsWereSent(UUID[] alarms) {
    return database
        .sql("insert into alarm (id) select id from unnest(?) as id returning id")
        .param(alarms)
        .query(UUID.class)
        .list();
  }

  List<UUID> goodWhatWasWritten() {
    return database
        .sql("update alarm set seen = true where not seen returning id")
        .query(UUID.class)
        .list();
  }

  long goodSingleValue() {
    return database.sql("select count(*) from alarm").query(Long.class).single();
  }
}

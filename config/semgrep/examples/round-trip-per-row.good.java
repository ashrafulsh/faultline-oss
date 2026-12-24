class Good {

  private final JdbcClient database;
  private final JdbcTemplate template;
  private final RestClient service;

  void goodOneStatement(List<UUID> alarms) {
    database.sql("update alarm set acknowledged = true where id = any(?)").param(alarms).update();
  }

  void goodBatch(List<Alarm> alarms) {
    template.batchUpdate(
        "insert into alarm (id) values (?)",
        alarms.stream().map(alarm -> new Object[] {alarm.id()}).toList());
  }

  void goodLoopWithoutCalls(List<Alarm> alarms) {
    for (Alarm alarm : alarms) {
      alarm.clear();
    }
    template.batchUpdate("update alarm set state = 'CLEARED' where id = ?", rows(alarms));
  }

  String goodSingleCall(UUID alarm) {
    return service.get().uri("/alarms/{id}", alarm).retrieve().body(String.class);
  }

  void goodLoopOverChunks(List<UUID> alarms) {
    for (List<UUID> chunk : Chunks.of(alarms, 500)) {
      database.sql("update alarm set acknowledged = true where id = any(?)").param(chunk).update();
    }
  }
}

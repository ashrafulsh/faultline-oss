class Bad {

  private final JdbcClient database;
  private final JdbcTemplate template;
  private final RestClient service;
  private final StringRedisTemplate redis;
  private final KafkaTemplate<String, String> kafka;
  private final RabbitTemplate rabbit;

  void badForEachLoop(List<UUID> alarms) {
    for (UUID alarm : alarms) {
      database.sql("update alarm set acknowledged = true where id = ?").param(alarm).update();
    }
  }

  void badCountingLoop(List<UUID> alarms) {
    for (int at = 0; at < alarms.size(); at++) {
      service.get().uri("/alarms/{id}", alarms.get(at)).retrieve();
    }
  }

  void badWhile(Iterator<String> keys) {
    while (keys.hasNext()) {
      redis.delete(keys.next());
    }
  }

  void badForEachCall(List<String> texts) {
    texts.forEach(text -> kafka.send("topic", text));
  }

  void badForEachBlock(List<String> texts) {
    texts.forEach(
        text -> {
          rabbit.convertAndSend("queue", text);
        });
  }

  List<String> badStream(List<UUID> alarms) {
    return alarms.stream()
        .map(alarm -> template.queryForObject("select text from alarm where id = ?", String.class, alarm))
        .toList();
  }

  void badLastOfSeveralStatements(List<Alarm> alarms) {
    for (Alarm alarm : alarms) {
      alarm.clear();
      if (alarm.isCleared()) {
        template.update("update alarm set state = 'CLEARED' where id = ?", alarm.id());
      }
    }
  }
}

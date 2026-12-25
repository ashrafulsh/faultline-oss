package dev.faultline.platform.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.rabbitmq.client.AuthenticationFailureException;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.GetResponse;
import dev.faultline.platformtest.LocalRabbit;
import dev.faultline.platformtest.LocalService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;

class JobsIT extends MessagingTest {

  private static final String DEAD = JobEffects.QUEUE + ".dlq";
  private static final String IDLE = "fault.probe-idle";
  private static final String FORBIDDEN = "opsdesk.notify-email";
  private static final int DELIVERIES = 9;

  private static Connection adminConnection;
  private static Channel admin;

  @Autowired private JobEffects jobs;
  @Autowired private RabbitTemplate rabbit;
  @Autowired private MessageWork work;
  @Autowired private MeterRegistry metrics;
  @Autowired private JobConsumers readers;

  @BeforeAll
  static void connect() throws Exception {
    LocalService.rabbit().start();
    adminConnection = connectionOf(LocalRabbit.ADMIN, LocalRabbit.ADMIN);
    admin = adminConnection.createChannel();
  }

  @AfterAll
  static void disconnect() throws IOException {
    adminConnection.close();
  }

  @Test
  void jobLeavesWithItsChangeAndTakesEffectOnceAlsoWhenItComesTwice() {
    String key = freshKey();
    UUID job = enqueue(key, 7, 0);
    awaitJobs(key, 1);

    rabbit.send(JobEffects.QUEUE, JobEffects.QUEUE, message(job, VELDMARK, VELDMARK, key));
    UUID next = enqueue(key, 8, 0);
    awaitJobs(key, 2);

    assertThat(jobsDone(key)).containsExactly(7, 8);
    assertThat(jobs.tries(job)).isOne();
    assertThat(jobs.tries(next)).isOne();
  }

  @Test
  void f03T06_jobThatAlwaysFailsIsDeliveredNineTimesAndIsThenADeadLetter() throws IOException {
    admin.queuePurge(DEAD);
    Counter aside = DeadLetterTopics.counter(metrics, JobEffects.QUEUE, JobEffects.QUEUE);
    double before = aside.count();
    UUID job = enqueue(freshKey(), 1, Integer.MAX_VALUE);

    await().atMost(PATIENCE).until(() -> dead() == 1);

    assertThat(jobs.tries(job)).isEqualTo(DELIVERIES);
    await().atMost(PATIENCE).until(() -> aside.count() == before + 1);
  }

  @Test
  void f03T06_deadLetterIsKeptWhileItsQueueIsAway() throws IOException {
    admin.queuePurge(DEAD);
    admin.queueUnbind(DEAD, "dead", DEAD);
    try {
      UUID job = enqueue(freshKey(), 1, Integer.MAX_VALUE);
      await().atMost(PATIENCE).until(() -> jobs.tries(job) == DELIVERIES);
      await().during(Duration.ofSeconds(20)).atMost(PATIENCE).until(() -> dead() == 0);
    } finally {
      admin.queueBind(DEAD, "dead", DEAD);
    }
    await().atMost(Duration.ofSeconds(60)).until(() -> dead() == 1);
  }

  @Test
  void jobGivenBackDuringAnOutageIsNotCounted() throws Exception {
    admin.queuePurge(IDLE);
    admin.basicPublish(IDLE, IDLE, null, new byte[] {1});

    for (int time = 0; time < 3 * DELIVERIES; time++) {
      admin.basicNack(next(IDLE).getEnvelope().getDeliveryTag(), false, true);
    }

    admin.basicAck(next(IDLE).getEnvelope().getDeliveryTag(), false);
  }

  @Test
  void databaseOutageGivesTheJobBackWithoutCountingIt() throws Exception {
    Channel channel = mock(Channel.class);
    Message job = message(UUID.randomUUID(), VELDMARK, VELDMARK, freshKey());
    job.getMessageProperties().setDeliveryTag(7);
    LocalService.POSTGRES.pause();

    new JobListener(jobs, work, metrics).onMessage(job, channel);

    verify(channel).basicNack(7, false, true);
    verifyNoMoreInteractions(channel);
  }

  @Test
  void jobThatReachesNoQueueWaitsInTheOutbox() throws IOException {
    admin.queueUnbind(IDLE, IDLE, IDLE);
    List<UUID> lost;
    try {
      lost = publish(VELDMARK, List.of(job(IDLE, freshKey(), 1, 0)));
      await().during(Duration.ofSeconds(3)).atMost(PATIENCE).until(() -> waiting(lost) == 1);
    } finally {
      admin.queueBind(IDLE, IDLE, IDLE);
    }
    awaitSent(lost);
    admin.queuePurge(IDLE);
  }

  @Test
  void readerComesBackWhenItsLoginWorksAgain() {
    LocalRabbit broker = LocalService.rabbit();
    String key = freshKey();
    broker.control("change_password", "fault", "another");
    try {
      broker.control("close_all_user_connections", "fault", "test");
      await().during(Duration.ofSeconds(8)).atMost(PATIENCE).until(() -> true);
    } finally {
      broker.control("change_password", "fault", broker.passwordOf("fault"));
    }

    enqueue(key, 1, 0);

    awaitJobs(key, 1);
    assertThat(readers.areWell()).isTrue();
  }

  @Test
  void jobThatDoesNotNameItsTenantIsRefusedBeforeItIsStored() {
    Event foreign =
        new Event(
            Outbox.QUEUE + JobEffects.QUEUE,
            freshKey(),
            "probe",
            1,
            Instant.EPOCH,
            new JobEffects.Data(OSTREL, 1, 0));

    assertThatThrownBy(() -> publish(VELDMARK, List.of(foreign)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  static Stream<Message> jobsOfAWrongTenant() {
    UUID nobody = UUID.randomUUID();
    Message without = message(UUID.randomUUID(), VELDMARK, VELDMARK, freshKey());
    without.getMessageProperties().getHeaders().remove(Headers.TENANT_ID);
    return Stream.of(
        without,
        message(UUID.randomUUID(), nobody, nobody, nobody + ":1"),
        message(UUID.randomUUID(), VELDMARK, OSTREL, freshKey()),
        message(UUID.randomUUID(), VELDMARK, VELDMARK, OSTREL + ":1"));
  }

  @ParameterizedTest
  @MethodSource("jobsOfAWrongTenant")
  void f03T13_jobWithoutItsRightTenantIsADeadLetterAtOnce(Message wrong) throws IOException {
    admin.queuePurge(DEAD);

    rabbit.send(JobEffects.QUEUE, JobEffects.QUEUE, wrong);

    await().atMost(PATIENCE).until(() -> dead() == 1);
    assertThat(jobs.tries(UUID.fromString(wrong.getMessageProperties().getMessageId()))).isZero();
  }

  @Test
  void f03T10_queueOfAnotherHoldsBackOnlyItsOwnJobs() {
    String key = freshKey();
    List<UUID> held = publish(VELDMARK, List.of(job(FORBIDDEN, key, 1, 0)));

    enqueue(key, 2, 0);

    awaitJobs(key, 1);
    assertThat(waiting(held)).isOne();
    asOwner("update outbox_event set published_at = now() where id = ?", held.getFirst());
  }

  @Test
  void f03T10_serviceNeitherWritesNorReadsNorMakesTheQueueOfAnother() throws Exception {
    try (Connection intake = connectionOf("intake", LocalService.rabbit().passwordOf("intake"))) {
      assertThatThrownBy(() -> intake.createChannel().basicGet(FORBIDDEN, true))
          .hasStackTraceContaining("ACCESS_REFUSED");
      assertThatThrownBy(
              () -> intake.createChannel().queueDeclare("intake.own", true, false, false, Map.of()))
          .hasStackTraceContaining("ACCESS_REFUSED");
      assertThatCode(() -> intake.createChannel().basicGet("intake.discovery-job", true))
          .doesNotThrowAnyException();
      for (String exchange : List.of("", FORBIDDEN)) {
        Channel channel = intake.createChannel();
        channel.confirmSelect();
        channel.basicPublish(exchange, FORBIDDEN, null, new byte[] {1});
        assertThatThrownBy(() -> channel.waitForConfirms(5_000))
            .hasStackTraceContaining("ACCESS_REFUSED");
      }
    }
    assertThat(admin.messageCount(FORBIDDEN)).isZero();
  }

  @Test
  void f03T10_loginWithoutTheRightPasswordIsRefused() {
    for (String password : List.of("", "guess")) {
      assertThatThrownBy(() -> connectionOf("fault", password))
          .isInstanceOf(AuthenticationFailureException.class);
    }
    assertThatThrownBy(() -> connectionOf("guest", "guest"))
        .isInstanceOf(AuthenticationFailureException.class);
  }

  @Test
  void f03T11_kafkaGoesOnWhileAThousandJobsWaitForRabbit() {
    String before = freshKey();
    publish(VELDMARK, numbered(before, 1));
    awaitEffects(before, 1);
    String key = freshKey();
    LocalService.RABBITMQ.pause();
    List<UUID> waiting =
        publish(
            VELDMARK,
            IntStream.range(0, 1_000).mapToObj(n -> job(JobEffects.QUEUE, key, n, 0)).toList());

    publish(VELDMARK, numbered(key, 1));

    await().atMost(Duration.ofSeconds(2)).until(() -> effects.numbers(VELDMARK, key).size() == 1);
    assertThat(waiting(waiting)).isEqualTo(1_000);
    LocalService.RABBITMQ.resume();
    await().atMost(Duration.ofSeconds(90)).until(() -> jobsDone(key).size() == 1_000);
    awaitSent(waiting);
  }

  private UUID enqueue(String key, int number, int failures) {
    return publish(VELDMARK, List.of(job(JobEffects.QUEUE, key, number, failures))).getFirst();
  }

  private static Event job(String queue, String key, int number, int failures) {
    return new Event(
        Outbox.QUEUE + queue,
        key,
        "probe",
        1,
        Instant.EPOCH,
        new JobEffects.Data(VELDMARK, number, failures));
  }

  private static Message message(UUID id, UUID tenant, UUID tenantInside, String key) {
    MessageProperties properties = new MessageProperties();
    properties.setMessageId(id.toString());
    Headers.all(id, tenant, "probe", others()).forEach(properties::setHeader);
    properties.setHeader(Headers.KEY, key);
    return new Message(
        dev.faultline.platform.messaging.Message.JSON.writeValueAsBytes(
            new JobEffects.Data(tenantInside, 1, 0)),
        properties);
  }

  private static Map<String, String> others() {
    return Map.of(Headers.SCHEMA_VERSION, "1", Headers.OCCURRED_AT, Instant.EPOCH.toString());
  }

  private List<Integer> jobsDone(String key) {
    return effects.inTenant(
        VELDMARK,
        () ->
            database
                .sql(
                    """
                    select number from probe_effect
                     where consumer = ? and msg_key = ? order by id limit 2000
                    """)
                .params(JobEffects.QUEUE, key)
                .query(Integer.class)
                .list());
  }

  private void awaitJobs(String key, int count) {
    await().atMost(PATIENCE).until(() -> jobsDone(key).size() >= count);
  }

  private static long dead() throws IOException {
    return admin.messageCount(DEAD);
  }

  private static GetResponse next(String queue) {
    return await().atMost(PATIENCE).until(() -> admin.basicGet(queue, false), one -> one != null);
  }

  private static Connection connectionOf(String user, String password) throws Exception {
    ConnectionFactory factory = new ConnectionFactory();
    factory.setHost("127.0.0.1");
    factory.setPort(LocalService.rabbit().getMappedPort(5672));
    factory.setVirtualHost("faultline");
    factory.setUsername(user);
    factory.setPassword(password);
    factory.setAutomaticRecoveryEnabled(false);
    return factory.newConnection();
  }
}

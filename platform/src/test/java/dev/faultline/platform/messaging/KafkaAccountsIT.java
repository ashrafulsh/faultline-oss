package dev.faultline.platform.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import dev.faultline.brokers.KafkaSetup;
import dev.faultline.brokers.TopicList;
import dev.faultline.brokers.TopicPlan;
import dev.faultline.platformtest.LocalKafka;
import dev.faultline.platformtest.LocalService;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AlterConfigOp;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.ScramCredentialInfo;
import org.apache.kafka.clients.admin.ScramMechanism;
import org.apache.kafka.clients.admin.UserScramCredentialDeletion;
import org.apache.kafka.clients.admin.UserScramCredentialUpsertion;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.acl.AccessControlEntry;
import org.apache.kafka.common.acl.AclBinding;
import org.apache.kafka.common.acl.AclOperation;
import org.apache.kafka.common.acl.AclPermissionType;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.config.SaslConfigs;
import org.apache.kafka.common.config.TopicConfig;
import org.apache.kafka.common.errors.AuthorizationException;
import org.apache.kafka.common.errors.GroupAuthorizationException;
import org.apache.kafka.common.errors.SaslAuthenticationException;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.apache.kafka.common.errors.TransactionalIdAuthorizationException;
import org.apache.kafka.common.resource.PatternType;
import org.apache.kafka.common.resource.ResourcePattern;
import org.apache.kafka.common.resource.ResourceType;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.lifecycle.Startables;

class KafkaAccountsIT {

  private static final String CHANGED_NOTHING = "0 of them new; 0 rules changed";
  private static final LocalKafka KAFKA = LocalService.kafka();

  @BeforeAll
  static void start() {
    Startables.deepStart(KAFKA).join();
  }

  @ParameterizedTest
  @CsvSource({
    "intake, intake.raw-event.v1",
    "fault, fault.alarm-changed.v1",
    "fault, intake.raw-event.v1.dlt.fault-normaliser"
  })
  void f03T10_serviceWritesToItsOwnTopicsAndTheDeadLettersOfItsGroups(
      String service, String topic) {
    assertThatCode(() -> write(service, topic)).doesNotThrowAnyException();
  }

  @ParameterizedTest
  @CsvSource({
    "intake, fault.alarm-changed.v1",
    "fault, intake.raw-event.v1",
    "intake, intake.raw-event.v1.dlt.fault-normaliser",
    "fault, fault.alarm-changed.v1.dlt.opsdesk-tickets"
  })
  void f03T10_serviceCannotWriteToTheTopicOfAnother(String service, String topic) {
    assertThatThrownBy(() -> write(service, topic))
        .hasCauseInstanceOf(TopicAuthorizationException.class);
  }

  @Test
  void f03T10_serviceReadsOnlyWithItsOwnGroup() {
    assertThatThrownBy(() -> read("intake", "inventory.tenant-changed.v1", "fault-tenants"))
        .isInstanceOf(GroupAuthorizationException.class);
    assertThatThrownBy(() -> read("intake", "fault.alarm-changed.v1", "intake-tenants"))
        .isInstanceOf(TopicAuthorizationException.class);
    assertThatCode(() -> read("intake", "inventory.tenant-changed.v1", "intake-tenants"))
        .doesNotThrowAnyException();
    assertThatCode(() -> read("fault", "fault.alarm-changed.v1", "fault-live-7f3a"))
        .doesNotThrowAnyException();
  }

  @Test
  void onlyTheOwnerOfATopicReadsItsDeadLetters() {
    String letters = "intake.raw-event.v1.dlt.fault-normaliser";

    assertThatCode(() -> sizeOf("intake", letters)).doesNotThrowAnyException();
    assertThatThrownBy(() -> sizeOf("fault", letters))
        .isInstanceOf(TopicAuthorizationException.class);
  }

  @Test
  void serviceCannotTakeTheTransactionsOfAnother() {
    Map<String, Object> settings = quick(KAFKA.loginOf("intake"));
    settings.put(ProducerConfig.TRANSACTIONAL_ID_CONFIG, "fault-relay-0");
    try (KafkaProducer<String, String> producer = producer(settings)) {
      assertThatThrownBy(producer::initTransactions)
          .isInstanceOf(TransactionalIdAuthorizationException.class);
    }
  }

  @Test
  void serviceCannotMakeTopicsOrRules() {
    AclBinding everything = rule("fault", "intake.raw-event.v1");
    try (Admin fault = Admin.create(KAFKA.loginOf("fault"))) {
      assertThatThrownBy(
              () ->
                  fault
                      .createTopics(List.of(new NewTopic("fault.own.v1", 1, (short) 1)))
                      .all()
                      .get())
          .hasCauseInstanceOf(AuthorizationException.class);
      assertThatThrownBy(() -> fault.createAcls(List.of(everything)).all().get())
          .hasCauseInstanceOf(AuthorizationException.class);
    }
  }

  @Test
  void f03T10_loginWithoutTheRightPasswordIsRefused() {
    for (Map<String, Object> login :
        List.of(KAFKA.loginOf("fault", ""), KAFKA.loginOf("fault", "guess"), nobody())) {
      assertThatThrownBy(() -> askWith(login))
          .hasCauseInstanceOf(SaslAuthenticationException.class);
    }
    assertThatThrownBy(
            () -> askWith(Map.of(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, KAFKA.address())))
        .hasCauseInstanceOf(TimeoutException.class);
    assertThatCode(() -> askWith(KAFKA.loginOf("fault"))).doesNotThrowAnyException();
  }

  @Test
  void f03T10_otherContainerReachesOnlyTheAddressThatAsksForALogin() throws Exception {
    String address =
        KAFKA.getContainerInfo().getNetworkSettings().getNetworks().values().stream()
            .findFirst()
            .orElseThrow()
            .getIpAddress();
    try (GenericContainer<?> other = new GenericContainer<>(KAFKA.getDockerImageName())) {
      other
          .withExtraHost("kafka", address)
          .withEnv("KAFKA_HEAP_OPTS", "-Xmx96m")
          .withCopyToContainer(Transferable.of(settingsFile(Map.of())), "/nobody")
          .withCopyToContainer(Transferable.of(settingsFile(KAFKA.loginOf("fault"))), "/fault")
          .withCreateContainerCmdModifier(create -> create.withEntrypoint("sleep", "300"))
          .start();

      assertThat(other.execInContainer("nc", "-z", "-w", "2", "kafka", "9092").getExitCode())
          .isZero();
      assertThat(other.execInContainer("nc", "-z", "-w", "2", "kafka", "9093").getExitCode())
          .isNotZero();
      assertThat(other.execInContainer("nc", "-z", "-w", "2", "kafka", "9094").getExitCode())
          .isNotZero();
      assertThat(topicsSeenBy(other, "/fault")).contains("fault.alarm-changed.v1");
      assertThat(topicsSeenBy(other, "/nobody")).doesNotContain("fault.alarm-changed.v1");
    }
  }

  @Test
  void loginWithoutAPasswordInTheListIsTakenAway() throws Exception {
    try (Admin admin = KAFKA.admin()) {
      admin
          .alterUserScramCredentials(
              List.of(
                  new UserScramCredentialUpsertion(
                      "former",
                      new ScramCredentialInfo(ScramMechanism.SCRAM_SHA_512, 4_096),
                      "former-password")))
          .all()
          .get();
      assertThat(admin.describeUserScramCredentials().users().get()).contains("former");

      KAFKA.setUp();

      assertThat(admin.describeUserScramCredentials().users().get())
          .containsExactlyInAnyOrder("admin", "fault", "intake", "inventory");
    }
  }

  @Test
  void serviceSendsAgainWhenItsLoginComesBack() {
    new ApplicationContextRunner()
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withPropertyValues(
            "spring.config.import=classpath:platform.yaml",
            "spring.application.name=intake",
            "KAFKA_ADDRESS=" + KAFKA.address(),
            "spring.kafka.properties[sasl.jaas.config]="
                + KAFKA.loginOf("intake").get(SaslConfigs.SASL_JAAS_CONFIG))
        .withConfiguration(
            AutoConfigurations.of(ProducerAutoConfiguration.class, KafkaAutoConfiguration.class))
        .run(
            service -> {
              KafkaTemplate<Object, Object> kafka =
                  service.getBean(
                      "kafkaTemplate",
                      new ParameterizedTypeReference<KafkaTemplate<Object, Object>>() {});
              try {
                try (Admin admin = KAFKA.admin()) {
                  admin
                      .alterUserScramCredentials(
                          List.of(
                              new UserScramCredentialDeletion(
                                  "intake", ScramMechanism.SCRAM_SHA_512)))
                      .all()
                      .get();
                }
                await()
                    .atMost(Duration.ofSeconds(20))
                    .untilAsserted(
                        () ->
                            assertThatThrownBy(() -> kafka.send("intake.raw-event.v1", "x").get())
                                .hasRootCauseInstanceOf(SaslAuthenticationException.class));
              } finally {
                KAFKA.setUp();
              }
              await()
                  .atMost(Duration.ofSeconds(20))
                  .ignoreExceptions()
                  .until(() -> kafka.send("intake.raw-event.v1", "x").get() != null);
            });
  }

  @Test
  void secondSetupChangesNothingAndRepairsWhatOthersChanged() throws Exception {
    KAFKA.setUp();
    assertThat(KAFKA.setUp()).contains(CHANGED_NOTHING);
    ConfigResource topic = new ConfigResource(ConfigResource.Type.TOPIC, "intake.metric-batch.v1");
    ConfigEntry forever = new ConfigEntry(TopicConfig.RETENTION_MS_CONFIG, "-1");
    try (Admin admin = KAFKA.admin()) {
      admin.createAcls(List.of(rule("fault", "intake.metric-batch.v1"))).all().get();
      admin
          .incrementalAlterConfigs(
              Map.of(topic, List.of(new AlterConfigOp(forever, AlterConfigOp.OpType.SET))))
          .all()
          .get();

      assertThat(KAFKA.setUp()).contains("0 of them new; 1 rules changed");

      assertThat(
              admin
                  .describeConfigs(List.of(topic))
                  .all()
                  .get()
                  .get(topic)
                  .get(TopicConfig.RETENTION_MS_CONFIG)
                  .value())
          .isEqualTo("86400000");
    }
    assertThat(KAFKA.setUp()).contains(CHANGED_NOTHING);
  }

  @Test
  void oneDeviceCannotFillTheDiskWithEvents() throws Exception {
    KAFKA.setUp();
    List<ConfigResource> topics =
        Stream.of("intake.raw-event.v1", "intake.raw-event.v1.dlt.fault-normaliser")
            .map(name -> new ConfigResource(ConfigResource.Type.TOPIC, name))
            .toList();
    try (Admin admin = KAFKA.admin()) {
      assertThat(admin.describeConfigs(topics).all().get().values())
          .hasSize(2)
          .allSatisfy(
              settings -> {
                assertThat(settings.get(TopicConfig.RETENTION_BYTES_CONFIG).value())
                    .isEqualTo("1073741824");
                assertThat(settings.get(TopicConfig.SEGMENT_BYTES_CONFIG).value())
                    .isEqualTo("134217728");
              });
    }
  }

  @Test
  void otherNumberOfPartitionsIsRefused() {
    KAFKA.setUp();
    TopicList changed =
        new TopicList(
            Stream.of(new TopicPlan("intake.raw-event.v1", "intake", 13, 3, Map.of())).toList());
    try (Admin admin = KAFKA.admin()) {
      assertThatThrownBy(() -> new KafkaSetup(admin).apply(changed, Map.of()))
          .hasMessageContaining("intake.raw-event.v1");
    }
    assertThat(KAFKA.setUp()).contains(CHANGED_NOTHING);
  }

  private static void write(String service, String topic) throws Exception {
    try (KafkaProducer<String, String> producer = producer(quick(KAFKA.loginOf(service)))) {
      producer.send(new ProducerRecord<>(topic, "key", "value")).get(20, TimeUnit.SECONDS);
    }
  }

  private static void read(String service, String topic, String group) {
    Map<String, Object> settings = new HashMap<>(KAFKA.loginOf(service));
    settings.put(ConsumerConfig.GROUP_ID_CONFIG, group);
    try (KafkaConsumer<String, String> consumer =
        new KafkaConsumer<>(settings, new StringDeserializer(), new StringDeserializer())) {
      consumer.subscribe(List.of(topic));
      long end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
      while (consumer.assignment().isEmpty() && System.nanoTime() < end) {
        consumer.poll(Duration.ofMillis(200));
      }
      assertThat(consumer.assignment()).isNotEmpty();
    }
  }

  private static void sizeOf(String service, String topic) {
    TopicPartition only = new TopicPartition(topic, 0);
    try (KafkaConsumer<String, String> consumer =
        new KafkaConsumer<>(
            KAFKA.loginOf(service), new StringDeserializer(), new StringDeserializer())) {
      consumer.assign(List.of(only));
      consumer.seekToBeginning(List.of(only));
      consumer.poll(Duration.ofSeconds(5));
    }
  }

  private static void askWith(Map<String, Object> login) throws Exception {
    Map<String, Object> settings = new HashMap<>(login);
    settings.put(CommonClientConfigs.REQUEST_TIMEOUT_MS_CONFIG, 2_000);
    settings.put(CommonClientConfigs.DEFAULT_API_TIMEOUT_MS_CONFIG, 4_000);
    try (Admin admin = Admin.create(settings)) {
      admin.listTopics().names().get();
    }
  }

  private static String topicsSeenBy(GenericContainer<?> other, String login) throws Exception {
    return other
        .execInContainer(
            "/opt/kafka/bin/kafka-topics.sh",
            "--bootstrap-server",
            "kafka:9092",
            "--command-config",
            login,
            "--list")
        .getStdout();
  }

  private static String settingsFile(Map<String, Object> login) {
    Map<String, Object> settings = new HashMap<>(login);
    settings.remove(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG);
    settings.put(CommonClientConfigs.REQUEST_TIMEOUT_MS_CONFIG, 4_000);
    settings.put(CommonClientConfigs.DEFAULT_API_TIMEOUT_MS_CONFIG, 8_000);
    return settings.entrySet().stream()
        .map(setting -> setting.getKey() + "=" + setting.getValue())
        .collect(Collectors.joining("\n"));
  }

  private static Map<String, Object> nobody() {
    return KAFKA.loginOf("nobody", "nothing");
  }

  private static Map<String, Object> quick(Map<String, Object> login) {
    Map<String, Object> settings = new HashMap<>(login);
    settings.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 15_000);
    return settings;
  }

  private static KafkaProducer<String, String> producer(Map<String, Object> settings) {
    return new KafkaProducer<>(settings, new StringSerializer(), new StringSerializer());
  }

  private static AclBinding rule(String service, String topic) {
    return new AclBinding(
        new ResourcePattern(ResourceType.TOPIC, topic, PatternType.LITERAL),
        new AccessControlEntry(
            "User:" + service, "*", AclOperation.WRITE, AclPermissionType.ALLOW));
  }
}

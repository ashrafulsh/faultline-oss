package dev.faultline.platform.web;

import static dev.faultline.platformtest.TestIdentity.OSTREL;
import static dev.faultline.platformtest.TestIdentity.VELDMARK;
import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.platform.tenancy.Tenant;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.EntityExchangeResult;

class IdempotencyIT extends WritesTest {

  private static final String REPLAYED = "Idempotency-Replayed";

  @Test
  void f03T07_theSameCallAgainGetsTheStoredAnswer() {
    String key = fresh();
    String text = fresh();

    EntityExchangeResult<String> first = post(SOMEBODY, key, text);
    EntityExchangeResult<String> again = post(SOMEBODY, key, text);

    assertThat(first.getStatus().value()).isEqualTo(201);
    assertThat(first.getResponseHeaders().containsHeader(REPLAYED)).isFalse();
    assertThat(again.getStatus().value()).isEqualTo(201);
    assertThat(again.getResponseHeaders().getFirst(REPLAYED)).isEqualTo("true");
    assertThat(again.getResponseBody()).isEqualTo(first.getResponseBody()).contains(text);
    assertThat(List.of(HttpHeaders.LOCATION, HttpHeaders.ETAG, HttpHeaders.CONTENT_TYPE))
        .allSatisfy(
            header ->
                assertThat(again.getResponseHeaders().get(header))
                    .isNotEmpty()
                    .isEqualTo(first.getResponseHeaders().get(header)));
    assertThat(notes(VELDMARK, text)).isOne();
  }

  @Test
  void f03T07_twentyCallsAtOnceWithOneKeyMakeOneRow() throws Exception {
    String key = fresh();
    String text = "slow" + fresh();
    int runsBefore = NotesController.SLOW_RUNS.get();
    List<EntityExchangeResult<String>> answers = new ArrayList<>();
    try (ExecutorService callers = Executors.newFixedThreadPool(20)) {
      List<Future<EntityExchangeResult<String>>> calls = new ArrayList<>();
      for (int call = 0; call < 20; call++) {
        calls.add(callers.submit(() -> post(SOMEBODY, key, text)));
      }
      for (Future<EntityExchangeResult<String>> call : calls) {
        answers.add(call.get());
      }
    }

    assertThat(NotesController.SLOW_RUNS.get() - runsBefore).isOne();
    assertThat(notes(VELDMARK, text)).isOne();
    assertThat(answers)
        .filteredOn(answer -> answer.getStatus().value() != 201)
        .isNotEmpty()
        .allSatisfy(answer -> refused(answer, 409, "in-progress"));
    assertThat(answers)
        .filteredOn(answer -> answer.getStatus().value() == 201)
        .filteredOn(answer -> !answer.getResponseHeaders().containsHeader(REPLAYED))
        .hasSize(1);
  }

  @Test
  void f03T07_theSameKeyWithAnotherRequestIsRefused() {
    String key = fresh();
    String text = fresh();
    post(SOMEBODY, key, text);

    refused(post(SOMEBODY, key, text + "x"), 422, "idempotency-mismatch");
    refused(
        call(
            HttpMethod.POST,
            NOTES + "?other=1",
            SOMEBODY,
            text,
            headers -> headers.set("Idempotency-Key", key)),
        422,
        "idempotency-mismatch");

    assertThat(notes(VELDMARK, text + "x")).isZero();
    assertThat(notes(VELDMARK, text)).isOne();
  }

  @Test
  void aKeyBelongsToOnePersonOfOneOperator() {
    String key = fresh();
    String text = fresh();

    post(SOMEBODY, key, text);
    post(PEOPLE.staff(VELDMARK, "noc_operator"), key, text);
    post(PEOPLE.staff(OSTREL, "noc_operator"), key, text);

    assertThat(notes(VELDMARK, text)).isEqualTo(2);
    assertThat(notes(OSTREL, text)).isOne();
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "1234567", "two words 123", "semicolon;12", "umlaut-äöü"})
  void aKeyThatIsMissingOrUnusableIsRefused(@Nullable String key) {
    String text = fresh();

    refused(post(SOMEBODY, key, text), 400, "idempotency-key-missing");

    assertThat(notes(VELDMARK, text)).isZero();
  }

  @Test
  void anAddressWrittenInAnotherWayIsUnderTheSameRule() {
    String text = fresh();

    EntityExchangeResult<String> answer =
        client
            .post()
            .uri(
                address ->
                    URI.create(address.path(NOTES).build().toString().replace("/api/", "/%61pi/")))
            .headers(all -> all.setBearerAuth(SOMEBODY))
            .contentType(MediaType.APPLICATION_JSON)
            .body("{\"text\": \"" + text + "\"}")
            .exchange()
            .expectBody(String.class)
            .returnResult();

    refused(answer, 400, "idempotency-key-missing");
    assertThat(notes(VELDMARK, text)).isZero();
  }

  @Test
  void keysOf8And64CharactersAreGoodAndOf65NotAnyMore() {
    String unique = fresh().substring(0, 8);
    assertThat(post(SOMEBODY, unique, fresh()).getStatus().value()).isEqualTo(201);
    assertThat(post(SOMEBODY, unique + "_-".repeat(28), fresh()).getStatus().value())
        .isEqualTo(201);
    refused(post(SOMEBODY, unique + "k".repeat(57), fresh()), 400, "idempotency-key-missing");
  }

  @ParameterizedTest
  @ValueSource(strings = {"broken", "declined", "duplicate"})
  void aCallThatFailsLeavesNothingAndItsKeyStaysFree(String kind) {
    String key = fresh();
    String text = kind + fresh();

    int status = post(SOMEBODY, key, text).getStatus().value();

    assertThat(status).isEqualTo(kind.equals("broken") ? 500 : 409);
    assertThat(notes(VELDMARK, text)).isZero();
    assertThat(post(SOMEBODY, key, fresh()).getStatus().value()).isEqualTo(201);
  }

  @Test
  void aKeyMayBeUsedAgainAfterADay() {
    String key = fresh();
    String text = fresh();
    post(SOMEBODY, key, text);
    age(key, "23 hours 59 minutes");
    refused(post(SOMEBODY, key, text + "x"), 422, "idempotency-mismatch");
    age(key, "24 hours");

    assertThat(post(SOMEBODY, key, text + "x").getStatus().value()).isEqualTo(201);
    assertThat(post(SOMEBODY, key, text + "x").getResponseHeaders().getFirst(REPLAYED))
        .isEqualTo("true");
    assertThat(notes(VELDMARK, text + "x")).isOne();
  }

  @Test
  void keysOfPlatformAdministratorsStandUnderThePlatform() {
    String key = fresh();
    String text = fresh();
    String administrator = PEOPLE.withoutTenant("platform_admin");

    EntityExchangeResult<String> first = notice(administrator, key, text);
    EntityExchangeResult<String> again = notice(administrator, key, text);

    assertThat(first.getStatus().value()).isEqualTo(201);
    assertThat(again.getResponseHeaders().getFirst(REPLAYED)).isEqualTo("true");
    assertThat(notes(Tenant.PLATFORM, text)).isOne();
    refused(notice(SOMEBODY, fresh(), text), 403, "permission-denied");
  }

  @Test
  void aRequestLargerThanOneMebibyteIsRefused() {
    refused(post(SOMEBODY, fresh(), "x".repeat(1024 * 1024)), 413, "content-too-large");
  }

  @Test
  void aHandlerMaySayThatItTakesMore() {
    String most = "x".repeat(2 * 1024 * 1024 - 11);

    assertThat(file(most).getResponseBody()).isEqualTo(String.valueOf(most.length()));
    refused(file(most + "x"), 413, "content-too-large");
  }

  private EntityExchangeResult<String> file(String text) {
    return call(
        HttpMethod.POST,
        "/api/probe/v1/files",
        SOMEBODY,
        text,
        headers -> headers.set("Idempotency-Key", fresh()));
  }

  private EntityExchangeResult<String> notice(String token, String key, String text) {
    return call(
        HttpMethod.POST,
        "/api/probe/v1/notices",
        token,
        text,
        headers -> headers.set("Idempotency-Key", key));
  }

  private EntityExchangeResult<String> post(String token, @Nullable String key, String text) {
    return call(
        HttpMethod.POST,
        NOTES,
        token,
        text,
        headers -> {
          if (key != null) {
            headers.set("Idempotency-Key", key);
          }
        });
  }

  private void age(String key, String time) {
    UUID tenant = VELDMARK;
    int aged =
        in(
            tenant,
            () ->
                database
                    .sql(
                        "update idempotency_key set created_at = now() - ?::interval where key = ?")
                    .params(time, key)
                    .update());
    assertThat(aged).isOne();
  }
}

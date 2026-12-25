package dev.faultline.gateway.adapter.session;

import static dev.faultline.platformtest.LocalService.REDIS;
import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.platformtest.LocalKeycloak;
import dev.faultline.platformtest.TestBrowser;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class OutagesIT extends SignedInPeople {

  private static final String EVENTS = GATEWAY + "/api/fault/v1/slice-events";

  @AfterEach
  void everythingAnswersAgain() {
    REDIS.resume();
    LocalKeycloak.resume();
  }

  @Test
  void openSessionWorksWithoutKeycloakUntilItsTokenEnds() {
    try (TestBrowser browser = new TestBrowser()) {
      signIn(browser, "mira.holt", "/");
      LocalKeycloak.pause();

      assertThat(browser.get(EVENTS).statusCode()).isEqualTo(204);
      accessTokenEndsIn(browser, Duration.ofSeconds(40));
      assertThat(browser.get(EVENTS).statusCode()).isEqualTo(204);
      accessTokenEndsIn(browser, Duration.ofSeconds(-1));
      HttpResponse<String> refused = browser.get(EVENTS);
      assertThat(refused.statusCode()).isEqualTo(503);
      assertThat(codeOf(refused)).isEqualTo("sign-in-unavailable");

      LocalKeycloak.resume();
      assertThat(browser.get(EVENTS).statusCode()).isEqualTo(204);
    }
  }

  @Test
  void openSessionKeepsItsOperatorWhileInventoryIsAway() {
    try (TestBrowser browser = new TestBrowser()) {
      signIn(browser, "mira.holt", "/");
      session(browser);
      inventoryAway = true;

      assertThat(session(browser).at("/tenant/slug").asString()).isEqualTo("veldmark");
    }
  }

  @Test
  void loginWithoutKeycloakEndsOnAPageAndNotInALoop() {
    LocalKeycloak.pause();
    try (TestBrowser browser = new TestBrowser()) {
      HttpResponse<String> page = browser.follow(browser.get(GATEWAY + "/login?returnTo=/events"));

      assertThat(page.uri()).hasToString(GATEWAY + "/sign-in/away?returnTo=%2Fevents");
      assertThat(page.statusCode()).isEqualTo(503);
      assertThat(page.body()).contains("page under test");
    }
  }

  @Test
  void withoutTheSessionStorePagesAndProbesLiveOnAndTheRestSaysWhy() {
    try (TestBrowser browser = new TestBrowser()) {
      signIn(browser, "mira.holt", "/");
      REDIS.pause();

      for (String path : new String[] {"/api/session", "/api/fault/v1/slice-events"}) {
        HttpResponse<String> refused = browser.get(GATEWAY + path);
        assertThat(refused.statusCode()).as(path).isEqualTo(503);
        assertThat(codeOf(refused)).isEqualTo("sign-in-unavailable");
      }
      assertThat(TestBrowser.target(browser.get(GATEWAY + "/login")))
          .isEqualTo(GATEWAY + "/sign-in/away?returnTo=%2F");
      assertThat(browser.get(GATEWAY + "/events").statusCode()).isEqualTo(200);
      assertThat(browser.get(GATEWAY + "/actuator/health/readiness").statusCode()).isEqualTo(200);

      REDIS.resume();
      session(browser);
    }
  }
}

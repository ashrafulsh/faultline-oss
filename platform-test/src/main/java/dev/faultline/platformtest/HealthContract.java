package dev.faultline.platformtest;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
public abstract class HealthContract {

  @LocalServerPort private int port;

  @ParameterizedTest
  @ValueSource(strings = {"liveness", "readiness"})
  void probeAnswersUp(String probe) throws IOException, InterruptedException {
    HttpResponse<String> answer = get("/actuator/health/" + probe);

    assertThat(answer.statusCode()).isEqualTo(200);
    assertThat(answer.body()).contains("\"status\":\"UP\"");
  }

  @ParameterizedTest
  @ValueSource(strings = {"env", "heapdump", "beans"})
  void sensitiveActuatorEndpointIsNotExposed(String endpoint)
      throws IOException, InterruptedException {
    assertThat(get("/actuator/" + endpoint).statusCode()).isEqualTo(404);
  }

  private HttpResponse<String> get(String path) throws IOException, InterruptedException {
    try (HttpClient client = HttpClient.newHttpClient()) {
      HttpRequest request =
          HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build();
      return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
  }
}

package dev.faultline.platformtest;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.yaml.snakeyaml.Yaml;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
public abstract class EndpointRefusals {

  private static final Path CONTRACTS = PinnedImages.REPOSITORY.resolve("contracts");
  private static final Set<String> METHODS = Set.of("get", "post", "put", "patch", "delete");
  private static final Map<String, Map<String, List<String>>> MATRIX =
      EndpointRefusals.<Map<String, Map<String, List<String>>>>part(
          "permissions.yaml", "permissions");
  private static final Set<String> ROLES =
      MATRIX.values().stream()
          .flatMap(scopes -> scopes.values().stream())
          .flatMap(Collection::stream)
          .collect(Collectors.toCollection(TreeSet::new));

  @Autowired private RestTestClient client;

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  private RequestMappingHandlerMapping endpoints;

  @Value("${spring.application.name}")
  private String service;

  @Value("${spring.datasource.url:}")
  private String database;

  private record Operation(
      String method, String path, @Nullable String permission, MediaType takes) {

    boolean isInternal() {
      return path.startsWith("/internal/");
    }

    @Override
    public String toString() {
      return method.toUpperCase(Locale.ROOT) + " " + path;
    }
  }

  @Test
  void f02T04_contractAndCodeNameTheSameEndpoints() {
    Set<String> inCode = new HashSet<>();
    endpoints.getHandlerMethods().entrySet().stream()
        .filter(handler -> handler.getValue().getBeanType().getName().startsWith("dev.faultline."))
        .map(Map.Entry::getKey)
        .forEach(
            mapping ->
                mapping
                    .getMethodsCondition()
                    .getMethods()
                    .forEach(
                        method ->
                            mapping
                                .getPatternValues()
                                .forEach(path -> inCode.add(method + " " + path))));

    assertThat(operations().map(Operation::toString)).containsExactlyInAnyOrderElementsOf(inCode);
  }

  @TestFactory
  Stream<DynamicTest> f02T04_operationOpensOnlyToTheRolesOfItsPermission() {
    return operations()
        .map(
            operation ->
                DynamicTest.dynamicTest(operation.toString(), () -> assertGuarded(operation)));
  }

  private void assertGuarded(Operation operation) {
    assertThat(operation.permission()).as("x-permission").isNotNull();
    assertThat(statusOf(operation, null)).isEqualTo(401);
    assertThat(statusOf(operation, "rubbish")).isEqualTo(401);
    if (operation.isInternal()) {
      assertOpenToPlatformAdministratorsInside(operation);
      return;
    }
    if (operation.permission().equals("signed-in")) {
      return;
    }
    Map<String, List<String>> scopes = MATRIX.get(operation.permission());
    assertThat(scopes).as(operation.permission()).isNotNull();
    assertThat(ROLES)
        .allSatisfy(
            role -> {
              boolean ofPlatform = role.equals("platform_admin");
              boolean opens =
                  scopes.getOrDefault(ofPlatform ? "platform" : "tenant", List.of()).contains(role);
              TestIdentity people = TestIdentity.shared();
              int status =
                  statusOf(
                      operation,
                      ofPlatform
                          ? people.withoutTenant(role)
                          : people.staff(TestIdentity.VELDMARK, role));
              if (opens) {
                assertThat(status).isNotIn(401, 403);
              } else {
                assertThat(status).isEqualTo(403);
              }
            });
  }

  private void assertOpenToPlatformAdministratorsInside(Operation operation) {
    TestIdentity people = TestIdentity.shared();
    assertThat(operation.permission()).isEqualTo("platform-admin");
    assertThat(statusOf(operation, people.withoutTenant("platform_admin"))).isEqualTo(401);
    assertThat(ROLES)
        .allSatisfy(
            role -> {
              int status = statusOf(operation, people.inside(role));
              if (role.equals("platform_admin")) {
                assertThat(status).isNotIn(401, 403);
              } else {
                assertThat(status).isEqualTo(403);
              }
            });
  }

  private int statusOf(Operation operation, @Nullable String token) {
    return client
        .method(HttpMethod.valueOf(operation.method().toUpperCase(Locale.ROOT)))
        .uri(operation.path().replaceAll("\\{[^}]+}", UUID.randomUUID().toString()))
        .headers(
            headers -> {
              headers.setContentType(operation.takes());
              if (token != null) {
                headers.setBearerAuth(token);
              }
            })
        .exchange()
        .expectBody()
        .returnResult()
        .getStatus()
        .value();
  }

  private Stream<Operation> operations() {
    return Stream.of(service, "internal", database.isEmpty() ? "" : "audit")
        .map(name -> "openapi/" + name + ".yaml")
        .filter(file -> Files.exists(CONTRACTS.resolve(file)))
        .flatMap(this::operations);
  }

  private Stream<Operation> operations(String file) {
    Map<String, Map<String, Object>> paths = part(file, "paths");
    return paths.entrySet().stream()
        .flatMap(
            path ->
                path.getValue().entrySet().stream()
                    .filter(entry -> METHODS.contains(entry.getKey()))
                    .map(
                        entry ->
                            new Operation(
                                entry.getKey(),
                                path.getKey().replace("{service}", service),
                                (String) ((Map<?, ?>) entry.getValue()).get("x-permission"),
                                takes((Map<?, ?>) entry.getValue()))));
  }

  private static MediaType takes(Map<?, ?> operation) {
    return operation.get("requestBody") instanceof Map<?, ?> body
            && body.get("content") instanceof Map<?, ?> content
        ? MediaType.parseMediaType((String) content.keySet().iterator().next())
        : MediaType.APPLICATION_JSON;
  }

  private static <T> T part(String file, String name) {
    try {
      Map<String, T> content = new Yaml().load(Files.readString(CONTRACTS.resolve(file)));
      return content.get(name);
    } catch (IOException missing) {
      throw new UncheckedIOException(missing);
    }
  }
}

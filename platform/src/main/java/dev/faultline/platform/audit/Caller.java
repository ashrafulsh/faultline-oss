package dev.faultline.platform.audit;

import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

public record Caller(
    @Nullable String id, @Nullable String name, @Nullable String address, @Nullable String trace) {

  private record Person(String id, @Nullable String name) {}

  private static final String CLIENT = "X-Faultline-Client";
  private static final ScopedValue<Person> ON_BEHALF = ScopedValue.newInstance();

  public static <T> T onBehalfOf(String id, @Nullable String name, Supplier<T> job) {
    return ScopedValue.where(ON_BEHALF, new Person(id, name)).call(job::get);
  }

  public static Caller current() {
    Jwt person =
        SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken own
            ? own.getToken()
            : null;
    HttpServletRequest request =
        RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes served
            ? served.getRequest()
            : null;
    if (person == null && ON_BEHALF.isBound()) {
      Person asked = ON_BEHALF.get();
      return new Caller(asked.id(), asked.name(), null, MDC.get("traceId"));
    }
    return new Caller(
        person == null ? null : person.getSubject(),
        person == null ? null : person.getClaimAsString("preferred_username"),
        request == null ? null : address(request),
        MDC.get("traceId"));
  }

  private static @Nullable String address(HttpServletRequest request) {
    String told = request.getHeader(CLIENT);
    try {
      byte[] address =
          InetAddress.ofLiteral(told == null ? request.getRemoteAddr() : told).getAddress();
      return InetAddress.getByAddress(address).getHostAddress();
    } catch (IllegalArgumentException | UnknownHostException noAddress) {
      return null;
    }
  }
}

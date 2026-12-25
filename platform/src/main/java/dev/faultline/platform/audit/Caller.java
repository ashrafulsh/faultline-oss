package dev.faultline.platform.audit;

import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

record Caller(
    @Nullable String id, @Nullable String name, @Nullable String address, @Nullable String trace) {

  private static final String CLIENT = "X-Faultline-Client";
  private static final Pattern TRACE =
      Pattern.compile("[0-9a-f]{2}-(?!0{32})([0-9a-f]{32})-[0-9a-f]{16}-[0-9a-f]{2}.*");

  static Caller current() {
    Jwt person =
        SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken own
            ? own.getToken()
            : null;
    HttpServletRequest request =
        RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes served
            ? served.getRequest()
            : null;
    return new Caller(
        person == null ? null : person.getSubject(),
        person == null ? null : person.getClaimAsString("preferred_username"),
        request == null ? null : address(request),
        request == null ? null : trace(request.getHeader("traceparent")));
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

  private static @Nullable String trace(@Nullable String header) {
    Matcher trace = TRACE.matcher(header == null ? "" : header);
    return trace.matches() ? trace.group(1) : null;
  }
}

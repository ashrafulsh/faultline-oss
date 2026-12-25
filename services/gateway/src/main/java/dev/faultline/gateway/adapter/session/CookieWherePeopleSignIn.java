package dev.faultline.gateway.adapter.session;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.session.web.http.CookieSerializer;

record CookieWherePeopleSignIn(CookieSerializer cookies, Supplier<String> key)
    implements CookieSerializer {

  private static final String ALGORITHM = "HmacSHA256";
  private static final String PURPOSE = "cookie:";
  private static final RequestMatcher NEEDS_A_SESSION =
      new OrRequestMatcher(
          PathPatternRequestMatcher.pathPattern("/api/**"),
          PathPatternRequestMatcher.pathPattern("/login/**"),
          PathPatternRequestMatcher.pathPattern("/logout"));

  @Override
  public void writeCookieValue(CookieValue value) {
    String id = value.getCookieValue();
    cookies.writeCookieValue(
        new CookieValue(
            value.getRequest(), value.getResponse(), id.isEmpty() ? id : id + "." + seal(id)));
  }

  @Override
  public List<String> readCookieValues(HttpServletRequest request) {
    return NEEDS_A_SESSION.matches(request)
        ? cookies.readCookieValues(request).stream().flatMap(this::sealedByUs).toList()
        : List.of();
  }

  private Stream<String> sealedByUs(String value) {
    int end = value.lastIndexOf('.');
    if (end < 1) {
      return Stream.empty();
    }
    String id = value.substring(0, end);
    boolean ours =
        MessageDigest.isEqual(
            seal(id).getBytes(StandardCharsets.UTF_8),
            value.substring(end + 1).getBytes(StandardCharsets.UTF_8));
    return ours ? Stream.of(id) : Stream.empty();
  }

  private String seal(String id) {
    try {
      Mac mac = Mac.getInstance(ALGORITHM);
      mac.init(new SecretKeySpec(key.get().getBytes(StandardCharsets.UTF_8), ALGORITHM));
      return Base64.getUrlEncoder()
          .withoutPadding()
          .encodeToString(mac.doFinal((PURPOSE + id).getBytes(StandardCharsets.UTF_8)));
    } catch (GeneralSecurityException missing) {
      throw new IllegalStateException(missing);
    }
  }
}

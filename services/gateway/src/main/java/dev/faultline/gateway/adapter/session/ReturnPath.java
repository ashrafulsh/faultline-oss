package dev.faultline.gateway.adapter.session;

import jakarta.servlet.http.HttpServletRequest;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

final class ReturnPath {

  private static final Pattern PAGE =
      Pattern.compile("/(?!/|login|logout|sign-in)[!-~&&[^\\\\]]{0,1000}");

  private ReturnPath() {}

  static String askedBy(HttpServletRequest request) {
    return of(request.getParameter(LoginStart.RETURN_TO));
  }

  static String of(@Nullable String asked) {
    return asked != null && PAGE.matcher(asked).matches() ? asked : "/";
  }
}

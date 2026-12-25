package dev.faultline.platform.web;

import jakarta.servlet.http.HttpServletRequest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;

public final class Versions {

  private static final Pattern TAG = Pattern.compile("\"(\\d{1,9})\"");

  private Versions() {}

  public static String tag(int version) {
    return "\"" + version + "\"";
  }

  public static int wanted(String ifMatch) {
    Matcher tag = TAG.matcher(ifMatch);
    if (!tag.matches()) {
      throw changedMeanwhile();
    }
    return Integer.parseInt(tag.group(1));
  }

  public static ErrorResponseException changedMeanwhile() {
    return Problems.refusal(
        HttpStatus.PRECONDITION_FAILED,
        "changed-meanwhile",
        "Somebody changed this meanwhile. Load it again and repeat your change.");
  }

  static void require(HttpServletRequest request) {
    if (request.getHeader(HttpHeaders.IF_MATCH) == null) {
      throw Problems.refusal(
          HttpStatus.PRECONDITION_REQUIRED,
          "if-match-missing",
          "Send the header If-Match with the ETag of what you changed.");
    }
  }
}

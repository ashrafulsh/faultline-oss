package dev.faultline.platform.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.jspecify.annotations.Nullable;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;

final class WriteRules extends RequestMappingHandlerAdapter {

  private static final String OUR_CODE = "dev.faultline.";
  private static final String API = "/api/";

  private final IdempotentCalls calls;

  WriteRules(IdempotentCalls calls) {
    this.calls = calls;
  }

  @Override
  protected @Nullable ModelAndView handleInternal(
      HttpServletRequest request, HttpServletResponse response, HandlerMethod handler)
      throws Exception {
    if (!isApi(request)
        || !handler.getBeanType().getName().startsWith(OUR_CODE)
        || handler.hasMethodAnnotation(OnlyReads.class)) {
      return super.handleInternal(request, response, handler);
    }
    return switch (request.getMethod()) {
      case "POST" ->
          calls.handle(
              request,
              response,
              largestBody(handler),
              (kept, answer) -> super.handleInternal(kept, answer, handler));
      case "PUT", "PATCH", "DELETE" -> {
        Versions.require(request);
        yield super.handleInternal(request, response, handler);
      }
      default -> super.handleInternal(request, response, handler);
    };
  }

  private static int largestBody(HandlerMethod handler) {
    LargestBody larger = handler.getMethodAnnotation(LargestBody.class);
    return larger == null ? 1 : larger.mebibytes();
  }

  private static boolean isApi(HttpServletRequest request) {
    Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
    return String.valueOf(pattern).startsWith(API);
  }
}

package dev.faultline.platform.identity;

import dev.faultline.platform.identity.Permission.Scope;
import dev.faultline.platform.web.Problems;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.servlet.resource.ResourceHttpRequestHandler;

final class PermissionCheck implements HandlerInterceptor {

  private static final String OUR_CODE = "dev.faultline.";
  private static final String PLATFORM_ROLE = "platform_admin";

  @Override
  public boolean preHandle(
      HttpServletRequest request, HttpServletResponse response, Object target) {
    if (!(target instanceof HandlerMethod handler) || !isOurs(handler)) {
      if (isHarmless(request, target)) {
        return true;
      }
      throw refusal("permission-denied", "This endpoint does not say who may call it.");
    }
    SignedIn person = SignedIn.current().orElseThrow();
    boolean ofPlatform = handler.hasMethodAnnotation(PlatformEndpoint.class);
    boolean belongs =
        ofPlatform
            ? person.tenant() == null && person.roles().contains(PLATFORM_ROLE)
            : person.tenant() != null;
    if (!belongs) {
      throw refusal(
          "permission-denied",
          ofPlatform
              ? "This is open to platform administrators only."
              : "This login does not belong to an operator.");
    }
    RequiresPermission required = handler.getMethodAnnotation(RequiresPermission.class);
    if (required != null) {
      require(required, ofPlatform, person.roles());
    }
    return true;
  }

  private static void require(RequiresPermission required, boolean ofPlatform, List<String> roles) {
    Set<Scope> enough =
        ofPlatform
            ? Set.of(Scope.PLATFORM)
            : required.narrowed()
                ? Set.of(Scope.TENANT, Scope.FOUR_EYES, Scope.OWN)
                : Set.of(Scope.TENANT);
    Permission permission = required.value();
    if (!permission.isHeldBy(roles, enough)) {
      ErrorResponseException refusal =
          refusal(
              "permission-denied",
              "You do not have the permission " + permission.code() + ". Ask your administrator.");
      ProblemDetail problem = refusal.getBody();
      problem.setProperty("permission", permission.code());
      throw refusal;
    }
  }

  private static ErrorResponseException refusal(String code, String detail) {
    return Problems.refusal(HttpStatus.FORBIDDEN, code, detail);
  }

  static SmartInitializingSingleton refusesUnguarded(RequestMappingHandlerMapping endpoints) {
    return () -> {
      List<String> open =
          endpoints.getHandlerMethods().values().stream()
              .filter(PermissionCheck::isOurs)
              .filter(
                  handler ->
                      handler.hasMethodAnnotation(RequiresPermission.class)
                          == handler.hasMethodAnnotation(SignedInIsEnough.class))
              .map(HandlerMethod::toString)
              .sorted()
              .toList();
      if (!open.isEmpty()) {
        throw new IllegalStateException(
            "these endpoints do not say who may call them: " + String.join(", ", open));
      }
    };
  }

  private static boolean isHarmless(HttpServletRequest request, Object target) {
    return HttpMethod.OPTIONS.matches(request.getMethod())
        || target instanceof ResourceHttpRequestHandler
        || target instanceof HandlerMethod handler
            && ErrorController.class.isAssignableFrom(handler.getBeanType());
  }

  private static boolean isOurs(HandlerMethod handler) {
    return handler.getBeanType().getName().startsWith(OUR_CODE)
        && !ErrorController.class.isAssignableFrom(handler.getBeanType());
  }
}

package dev.faultline.platform.identity;

import dev.faultline.platform.audit.Audit;
import dev.faultline.platform.identity.Permission.Scope;
import dev.faultline.platform.tenancy.Tenant;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.web.Problems;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.transaction.TransactionException;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.servlet.resource.ResourceHttpRequestHandler;

final class PermissionCheck implements HandlerInterceptor {

  private static final Logger LOG = LoggerFactory.getLogger(PermissionCheck.class);
  private static final String OUR_CODE = "dev.faultline.";

  private final Supplier<@Nullable Audit> audit;

  PermissionCheck(Supplier<@Nullable Audit> audit) {
    this.audit = audit;
  }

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
    try {
      require(handler, person);
    } catch (ErrorResponseException refused) {
      remember(request, handler, person);
      throw refused;
    }
    return true;
  }

  private static void require(HandlerMethod handler, SignedIn person) {
    PlatformEndpoint platform = handler.getMethodAnnotation(PlatformEndpoint.class);
    boolean ofPlatform = platform != null && !(platform.alsoTenants() && person.tenant() != null);
    boolean belongs = ofPlatform ? person.isOfPlatform() : person.tenant() != null;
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
  }

  private void remember(HttpServletRequest request, HandlerMethod handler, SignedIn person) {
    RequiresPermission required = handler.getMethodAnnotation(RequiresPermission.class);
    Permission permission = required == null ? null : required.value();
    boolean onlyReads =
        HttpMethod.GET.matches(request.getMethod()) || HttpMethod.HEAD.matches(request.getMethod());
    Audit entries = audit.get();
    if (entries == null || onlyReads && permission != Permission.AUDIT_READ) {
      return;
    }
    String endpoint =
        request.getMethod()
            + " "
            + request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
    try {
      entries.recordAttempt(
          TenantContext.current().orElse(Tenant.PLATFORM),
          "access.denied",
          permission == null ? "platform" : permission.code(),
          Map.of("endpoint", endpoint, "roles", person.roles()));
    } catch (DataAccessException | TransactionException unwritten) {
      LOG.error("a refused {} left no audit entry", endpoint, unwritten);
    }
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

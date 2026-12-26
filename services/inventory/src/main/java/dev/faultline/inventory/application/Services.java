package dev.faultline.inventory.application;

import dev.faultline.inventory.application.ResourceStore.Position;
import dev.faultline.inventory.application.ServiceStore.Filter;
import dev.faultline.inventory.domain.Group;
import dev.faultline.inventory.domain.Node;
import dev.faultline.inventory.domain.Service;
import dev.faultline.inventory.domain.ServicePlan;
import dev.faultline.inventory.domain.ServiceState;
import dev.faultline.platform.Uuid7;
import dev.faultline.platform.audit.Audit;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.web.Problems;
import dev.faultline.platform.web.Versions;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

@Component
@Transactional
public class Services {

  static final String OBJECT = "service";
  private static final int USERS_NAMED = 20;

  private final ServiceStore store;
  private final ResourceStore resources;
  private final InventoryNews news;
  private final Audit audit;
  private final Clock clock;

  Services(
      ServiceStore store, ResourceStore resources, InventoryNews news, Audit audit, Clock clock) {
    this.store = store;
    this.resources = resources;
    this.news = news;
    this.audit = audit;
    this.clock = clock;
  }

  @Transactional(readOnly = true)
  public List<Service> page(Filter filter, Position after, int most) {
    return store.page(filter, after, most);
  }

  @Transactional(readOnly = true)
  public Service get(UUID id) {
    return store.find(id).orElseThrow(Services::notFound);
  }

  public Service create(ServicePlan plan) {
    Dependencies.refuse(plan.faults());
    if (plan.state() != ServiceState.DESIGNED && plan.state() != ServiceState.ACTIVE) {
      throw Problems.refusal(
          HttpStatus.UNPROCESSABLE_CONTENT,
          "validation",
          "A new service is designed or active.",
          List.of(new Problems.FieldError("/state", "must be designed or active")));
    }
    UUID tenant = lock();
    Instant now = now();
    Service made = new Service(Uuid7.at(now), plan, 1, now, now);
    store.add(tenant, made);
    store.remember(tenant, made, List.of(), now);
    news.service(tenant, made, List.of(), now);
    audit.record("service.created", OBJECT, made.id().toString(), null, plan, null);
    return made;
  }

  public Service change(UUID id, int version, UnaryOperator<ServicePlan> wish) {
    UUID tenant = lock();
    Service before = expected(store, id, version);
    ServicePlan plan = wish.apply(before.plan());
    Dependencies.refuse(plan.faults());
    if (plan.equals(before.plan())) {
      return before;
    }
    ServiceState state = before.plan().state();
    if (state != plan.state() && !state.mayBecome(plan.state())) {
      throw Problems.refusal(
          HttpStatus.CONFLICT,
          "state-step",
          "The step from " + state.word() + " to " + plan.state().word() + " is not possible.");
    }
    Instant now = now();
    Service after = new Service(id, plan, version + 1, before.createdAt(), now);
    List<Group> groups = store.groups(id);
    store.replace(after);
    store.remember(tenant, after, groups, now);
    news.service(tenant, after, groups, now);
    audit.record("service.changed", OBJECT, id.toString(), before.plan(), plan, null);
    return after;
  }

  public void remove(UUID id, int version) {
    UUID tenant = lock();
    Service before = expected(store, id, version);
    if (!before.plan().state().mayGo()) {
      throw Problems.refusal(
          HttpStatus.CONFLICT, "state-step", "Terminate this service before you remove it.");
    }
    List<Node> users = store.usersOf(id, USERS_NAMED);
    if (!users.isEmpty()) {
      ProblemDetail problem = Problems.of(HttpStatus.CONFLICT, "in-use", "Other services need it.");
      problem.setProperty("users", users);
      throw new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
    }
    Instant now = now();
    store.remove(id, now);
    news.serviceGone(tenant, id, now);
    audit.record("service.removed", OBJECT, id.toString(), before.plan(), null, null);
  }

  static Service expected(ServiceStore store, UUID id, int version) {
    Service service = store.find(id).orElseThrow(Services::notFound);
    if (service.version() != version) {
      throw Versions.changedMeanwhile();
    }
    return service;
  }

  static ErrorResponseException notFound() {
    return Problems.refusal(
        HttpStatus.NOT_FOUND, "service-not-found", "There is no service with this id.");
  }

  private UUID lock() {
    UUID tenant = TenantContext.current().orElseThrow();
    resources.lockTree(tenant);
    return tenant;
  }

  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS);
  }
}

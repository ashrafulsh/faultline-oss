package dev.faultline.platformtest;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.AccessTarget.CodeUnitAccessTarget;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.lang.ArchRule;
import java.util.List;
import java.util.Set;

public final class ArchitectureRules {

  private static final String DOMAIN = "dev.faultline.*.domain..";
  private static final String APPLICATION = "dev.faultline.*.application..";
  private static final String ADAPTER = "dev.faultline.*.adapter..";
  private static final String CONFIG = "dev.faultline.*.config..";
  private static final String PLATFORM = "dev.faultline.platform..";
  private static final Set<String> DATABASE =
      Set.of(
          "org.springframework.jdbc.core.JdbcOperations",
          "org.springframework.jdbc.core.JdbcTemplate",
          "org.springframework.jdbc.core.simple.JdbcClient",
          "javax.sql.DataSource");
  private static final String TENANT_SWITCH = "dev.faultline.platform.tenancy.TenantSwitch";
  private static final String CLOCK = "java.time.Clock";

  private static final DescribedPredicate<JavaAccess<?>> READS_THE_WALL_CLOCK =
      DescribedPredicate.describe(
          "target reads the time without an injected clock",
          access ->
              access.getTarget() instanceof CodeUnitAccessTarget target
                  && readsTheWallClock(target));

  private ArchitectureRules() {}

  public static List<ArchRule> all() {
    return List.of(
        domainUsesOnlyJava(),
        innerLayersIgnoreAdapters(),
        servicesIgnoreEachOther(),
        timeComesFromTheInjectedClock(),
        everyStatementRunsInATransaction(),
        onlyInventoryActsForAnotherTenant());
  }

  public static ArchRule domainUsesOnlyJava() {
    return classes()
        .that()
        .resideInAPackage(DOMAIN)
        .should()
        .onlyDependOnClassesThat(resideInAnyPackage("java..", DOMAIN))
        .allowEmptyShould(true);
  }

  public static ArchRule innerLayersIgnoreAdapters() {
    return noClasses()
        .that()
        .resideInAnyPackage(DOMAIN, APPLICATION)
        .should()
        .dependOnClassesThat()
        .resideInAPackage(ADAPTER)
        .allowEmptyShould(true);
  }

  public static ArchRule servicesIgnoreEachOther() {
    return slices()
        .matching("dev.faultline.(*)..")
        .namingSlices("$1")
        .should()
        .notDependOnEachOther()
        .ignoreDependency(DescribedPredicate.alwaysTrue(), resideInAPackage(PLATFORM))
        .allowEmptyShould(true);
  }

  public static ArchRule timeComesFromTheInjectedClock() {
    return noClasses()
        .that(DescribedPredicate.not(resideInAPackage(CONFIG)))
        .should()
        .accessTargetWhere(READS_THE_WALL_CLOCK)
        .allowEmptyShould(true);
  }

  public static ArchRule everyStatementRunsInATransaction() {
    return classes()
        .that()
        .resideOutsideOfPackage(PLATFORM)
        .and(DescribedPredicate.describe("use the database", ArchitectureRules::usesTheDatabase))
        .should()
        .beAnnotatedWith("org.springframework.transaction.annotation.Transactional")
        .because("the tenant is set when a transaction begins")
        .allowEmptyShould(true);
  }

  public static ArchRule onlyInventoryActsForAnotherTenant() {
    return noClasses()
        .that()
        .resideOutsideOfPackages(PLATFORM, "dev.faultline.inventory..")
        .should()
        .dependOnClassesThat()
        .haveFullyQualifiedName(TENANT_SWITCH)
        .because("a platform administrator changes operators in one service only")
        .allowEmptyShould(true);
  }

  private static boolean usesTheDatabase(JavaClass type) {
    return type.getDirectDependenciesFromSelf().stream()
        .map(use -> use.getTargetClass().getName())
        .anyMatch(DATABASE::contains);
  }

  private static boolean readsTheWallClock(CodeUnitAccessTarget target) {
    String owner = target.getOwner().getName();
    boolean takesAClock =
        target.getRawParameterTypes().stream().anyMatch(type -> type.getName().equals(CLOCK));
    return switch (target.getName()) {
      case "now" -> owner.startsWith("java.time.") && !takesAClock;
      case "currentTimeMillis" -> owner.equals("java.lang.System");
      case "<init>" -> owner.equals("java.util.Date") && target.getRawParameterTypes().isEmpty();
      default -> owner.equals(CLOCK) && target.getName().startsWith("system");
    };
  }
}

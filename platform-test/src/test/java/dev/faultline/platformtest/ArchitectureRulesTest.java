package dev.faultline.platformtest;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import dev.faultline.fixture.adapter.out.RowsInATransaction;
import dev.faultline.fixture.adapter.out.RowsWithoutATransaction;
import dev.faultline.fixture.adapter.out.StoredAlarm;
import dev.faultline.fixture.application.ApplicationMakingItsOwnClock;
import dev.faultline.fixture.application.ApplicationReadingMilliseconds;
import dev.faultline.fixture.application.ApplicationReadingTheWallClock;
import dev.faultline.fixture.application.ApplicationUsingAdapter;
import dev.faultline.fixture.config.ConfigurationMakingTheClock;
import dev.faultline.fixture.domain.CleanDomain;
import dev.faultline.fixture.domain.DomainUsingSpring;
import dev.faultline.fixture.other.ActsForAnotherTenant;
import dev.faultline.fixture.other.UsesAnotherService;
import dev.faultline.fixture.other.UsesThePlatform;
import dev.faultline.inventory.ChangesOperators;
import dev.faultline.neighbour.NeighbourType;
import dev.faultline.platform.PlatformType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ArchitectureRulesTest {

  @Test
  void f00T03_domainMayNotUseAFramework() {
    assertViolated(ArchitectureRules.domainUsesOnlyJava(), DomainUsingSpring.class);
    assertHeld(ArchitectureRules.domainUsesOnlyJava(), CleanDomain.class);
  }

  @Test
  void innerLayersMayNotUseAnAdapter() {
    assertViolated(
        ArchitectureRules.innerLayersIgnoreAdapters(),
        ApplicationUsingAdapter.class,
        StoredAlarm.class);
  }

  @Test
  void serviceMayNotUseAnotherService() {
    assertViolated(
        ArchitectureRules.servicesIgnoreEachOther(), UsesAnotherService.class, NeighbourType.class);
    assertHeld(
        ArchitectureRules.servicesIgnoreEachOther(), UsesThePlatform.class, PlatformType.class);
  }

  @ParameterizedTest
  @ValueSource(
      classes = {
        ApplicationReadingTheWallClock.class,
        ApplicationReadingMilliseconds.class,
        ApplicationMakingItsOwnClock.class
      })
  void timeComesFromTheInjectedClock(Class<?> offender) {
    assertViolated(ArchitectureRules.timeComesFromTheInjectedClock(), offender);
    assertHeld(
        ArchitectureRules.timeComesFromTheInjectedClock(),
        CleanDomain.class,
        ConfigurationMakingTheClock.class);
  }

  @Test
  void repositoryWithoutATransactionIsRefused() {
    assertViolated(
        ArchitectureRules.everyStatementRunsInATransaction(), RowsWithoutATransaction.class);
    assertHeld(ArchitectureRules.everyStatementRunsInATransaction(), RowsInATransaction.class);
  }

  @Test
  void onlyInventoryMayActForAnotherTenant() {
    assertViolated(
        ArchitectureRules.onlyInventoryActsForAnotherTenant(), ActsForAnotherTenant.class);
    assertHeld(ArchitectureRules.onlyInventoryActsForAnotherTenant(), ChangesOperators.class);
  }

  private static void assertViolated(ArchRule rule, Class<?>... classes) {
    assertThat(violated(rule, classes)).as(rule.getDescription()).isTrue();
  }

  private static void assertHeld(ArchRule rule, Class<?>... classes) {
    assertThat(violated(rule, classes)).as(rule.getDescription()).isFalse();
  }

  private static boolean violated(ArchRule rule, Class<?>... classes) {
    return rule.evaluate(new ClassFileImporter().importClasses(classes)).hasViolation();
  }
}

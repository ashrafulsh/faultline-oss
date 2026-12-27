package dev.faultline.intake;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noConstructors;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import dev.faultline.platformtest.ServiceArchitecture;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.snmp4j.security.USM;

class ArchitectureTest extends ServiceArchitecture {

  private static final ArchRule CLOCKS_OF_THE_LISTENER_STAY_THERE =
      noConstructors()
          .that()
          .areDeclaredInClassesThat()
          .resideOutsideOfPackage("dev.faultline.intake.adapter.in.snmp..")
          .should()
          .haveRawParameterTypes(
              new DescribedPredicate<List<JavaClass>>("a USM made by somebody else") {
                @Override
                public boolean test(List<JavaClass> types) {
                  return types.stream().anyMatch(type -> type.isAssignableTo(USM.class));
                }
              })
          .because("each answer of a device to somebody else would move the clock of the listener");

  @Test
  void onlyTheListenerHoldsItsUsm() {
    CLOCKS_OF_THE_LISTENER_STAY_THERE.check(
        new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("dev.faultline.intake"));
    assertThat(
            CLOCKS_OF_THE_LISTENER_STAY_THERE
                .evaluate(new ClassFileImporter().importClasses(PollerWithTheWrongUsm.class))
                .hasViolation())
        .isTrue();
  }

  static final class PollerWithTheWrongUsm {
    PollerWithTheWrongUsm(USM trapUsm) {
      trapUsm.setEngineDiscoveryEnabled(true);
    }
  }
}

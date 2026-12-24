package dev.faultline.platformtest;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

public abstract class ServiceArchitecture {

  private static final JavaClasses PRODUCT_CLASSES =
      new ClassFileImporter()
          .withImportOption(new ImportOption.DoNotIncludeTests())
          .withImportOption(location -> !location.contains("platform-test"))
          .importPackages("dev.faultline");

  @Test
  void rulesSeeTheClassesOfThisService() {
    assertThat(PRODUCT_CLASSES)
        .anyMatch(type -> type.getPackageName().startsWith(getClass().getPackageName()));
  }

  @TestFactory
  Stream<DynamicTest> ruleHolds() {
    return ArchitectureRules.all().stream()
        .map(rule -> DynamicTest.dynamicTest(rule.getDescription(), () -> check(rule)));
  }

  private static void check(ArchRule rule) {
    rule.check(PRODUCT_CLASSES);
  }
}

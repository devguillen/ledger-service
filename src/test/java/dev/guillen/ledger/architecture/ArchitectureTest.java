package dev.guillen.ledger.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * Enforces the hexagonal dependency rule: adapters → application → domain, never backwards. Rules
 * fail on an empty layer, so a layer that silently disappears from the build is caught too.
 */
@AnalyzeClasses(
    packages = "dev.guillen.ledger",
    importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

  @ArchTest
  static final ArchRule domainDependsOnlyOnTheJdk =
      classes()
          .that()
          .resideInAPackage("dev.guillen.ledger.domain..")
          .should()
          .onlyDependOnClassesThat()
          .resideInAnyPackage("java..", "dev.guillen.ledger.domain..");

  @ArchTest
  static final ArchRule applicationDependsOnlyOnDomain =
      classes()
          .that()
          .resideInAPackage("dev.guillen.ledger.application..")
          .should()
          .onlyDependOnClassesThat()
          .resideInAnyPackage(
              "java..", "dev.guillen.ledger.domain..", "dev.guillen.ledger.application..");

  /** Balances change only through Ledger.post, which validates every leg before applying any. */
  @ArchTest
  static final ArchRule onlyTheLedgerAppliesPostings =
      noClasses()
          .that()
          .doNotHaveFullyQualifiedName("dev.guillen.ledger.domain.transaction.Ledger")
          .should()
          .callMethod("dev.guillen.ledger.domain.account.Account", "applyPosting", "long");

  @ArchTest
  static final ArchRule inboundAdaptersDoNotReachOutboundAdapters =
      noClasses()
          .that()
          .resideInAPackage("dev.guillen.ledger.adapters.in..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("dev.guillen.ledger.adapters.out..");

  @ArchTest
  static final ArchRule outboundAdaptersDoNotReachInboundAdapters =
      noClasses()
          .that()
          .resideInAPackage("dev.guillen.ledger.adapters.out..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("dev.guillen.ledger.adapters.in..");

  @ArchTest
  static final ArchRule outboundAdaptersAreIndependent =
      slices().matching("dev.guillen.ledger.adapters.out.(*)..").should().notDependOnEachOther();
}

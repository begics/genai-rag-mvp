package com.begics.extractor;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.importer.ImportOption.DoNotIncludeTests;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(packages = "com.begics.extractor", importOptions = DoNotIncludeTests.class)
class ArchitectureTest {
  @ArchTest
  static final ArchRule packageSlicesShouldBeFreeOfCycles =
      slices().matching("com.begics.extractor.(*)..").should().beFreeOfCycles();

  @ArchTest
  static final ArchRule extractionShouldNotDependOnWebOrSecurity =
      noClasses().that().resideInAPackage("com.begics.extractor.extraction..")
          .should().dependOnClassesThat().resideInAnyPackage(
              "com.begics.extractor.api..", "com.begics.extractor.security..");

  @ArchTest
  static final ArchRule storageShouldOnlyProvideInfrastructure =
      noClasses().that().resideInAPackage("com.begics.extractor.storage..")
          .should().dependOnClassesThat().resideInAnyPackage(
              "com.begics.extractor.api..", "com.begics.extractor.extraction..",
              "com.begics.extractor.security..");

  @ArchTest
  static final ArchRule securityShouldNotDependOnApplicationPackages =
      noClasses().that().resideInAPackage("com.begics.extractor.security..")
          .should().dependOnClassesThat().resideInAnyPackage(
              "com.begics.extractor.api..", "com.begics.extractor.extraction..",
              "com.begics.extractor.storage..");

  @ArchTest
  static final ArchRule extractorShouldNotDependOnRagServiceInternals =
      noClasses().that().resideInAPackage("com.begics.extractor..")
          .should().dependOnClassesThat().resideInAnyPackage(
              "com.begics.rag.api..", "com.begics.rag.service..", "com.begics.rag.store..",
              "com.begics.rag.preparation..", "com.begics.rag.retrieval..", "com.begics.rag.generation..");
}

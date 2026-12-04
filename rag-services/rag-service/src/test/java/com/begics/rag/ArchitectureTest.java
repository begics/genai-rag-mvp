package com.begics.rag;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.begics.rag.contract.IndexingTarget;
import com.begics.rag.preparation.IndexingJobWorker;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.core.importer.ImportOption.DoNotIncludeTests;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(locations = RagServiceLocationProvider.class, importOptions = DoNotIncludeTests.class)
class ArchitectureTest {
  @ArchTest
  static final ArchRule packageSlicesShouldBeFreeOfCycles =
      slices().matching("com.begics.rag.(*)..").should().beFreeOfCycles();

  @ArchTest
  static final ArchRule apiShouldNotDependOnInfrastructure =
      noClasses().that().resideInAPackage("com.begics.rag.api..")
          .should().dependOnClassesThat().resideInAnyPackage(
              "com.begics.rag.domain..", "com.begics.rag.model..", "com.begics.rag.storage..",
              "com.begics.rag.store..", "com.begics.rag.security..");

  @ArchTest
  static final ArchRule applicationShouldNotDependOnWebOrSecurity =
      noClasses().that().resideInAnyPackage(
              "com.begics.rag.service..", "com.begics.rag.improvement..", "com.begics.rag.document..")
          .should().dependOnClassesThat().resideInAnyPackage(
              "com.begics.rag.api..", "com.begics.rag.security..");

  @ArchTest
  static final ArchRule improvementShouldNotDependOnDocumentFeaturesOrStages =
      noClasses().that().resideInAPackage("com.begics.rag.improvement..")
          .should().dependOnClassesThat().resideInAnyPackage(
              "com.begics.rag.document..", "com.begics.rag.preparation..",
              "com.begics.rag.retrieval..", "com.begics.rag.generation..");

  @ArchTest
  static final ArchRule documentFeaturesShouldNotDependOnImprovementOrStages =
      noClasses().that().resideInAPackage("com.begics.rag.document..")
          .should().dependOnClassesThat().resideInAnyPackage(
              "com.begics.rag.improvement..", "com.begics.rag.preparation..",
              "com.begics.rag.retrieval..", "com.begics.rag.generation..");

  @ArchTest
  static final ArchRule stagesShouldNotDependOnFeaturePackages =
      noClasses().that().resideInAnyPackage(
              "com.begics.rag.preparation..", "com.begics.rag.retrieval..", "com.begics.rag.generation..")
          .should().dependOnClassesThat().resideInAnyPackage(
              "com.begics.rag.improvement..", "com.begics.rag.document..");

  @ArchTest
  static final ArchRule domainShouldNotDependOnApplicationPackages =
      noClasses().that().resideInAPackage("com.begics.rag.domain..")
          .should().dependOnClassesThat().resideInAnyPackage(
              "com.begics.rag.api..", "com.begics.rag.contract..", "com.begics.rag.model..",
              "com.begics.rag.security..", "com.begics.rag.service..", "com.begics.rag.improvement..",
              "com.begics.rag.document..", "com.begics.rag.preparation..",
              "com.begics.rag.storage..",
              "com.begics.rag.store..");

  @ArchTest
  static final ArchRule modelsShouldNotDependOnApplicationOrPersistence =
      noClasses().that().resideInAPackage("com.begics.rag.model..")
          .should().dependOnClassesThat().resideInAnyPackage(
              "com.begics.rag.api..", "com.begics.rag.contract..", "com.begics.rag.security..",
              "com.begics.rag.service..", "com.begics.rag.improvement..",
              "com.begics.rag.document..", "com.begics.rag.preparation..", "com.begics.rag.storage..",
              "com.begics.rag.store..");

  @ArchTest
  static final ArchRule persistenceShouldNotDependOnWebOrProviderPackages =
      noClasses().that().resideInAPackage("com.begics.rag.store..")
          .should().dependOnClassesThat().resideInAnyPackage(
              "com.begics.rag.api..", "com.begics.rag.contract..", "com.begics.rag.model..",
              "com.begics.rag.security..", "com.begics.rag.service..", "com.begics.rag.improvement..",
              "com.begics.rag.document..", "com.begics.rag.preparation..",
              "com.begics.rag.storage..");

  @ArchTest
  static final ArchRule securityShouldBeIndependentOfApplicationPackages =
      noClasses().that().resideInAPackage("com.begics.rag.security..")
          .should().dependOnClassesThat().resideInAnyPackage(
              "com.begics.rag.api..", "com.begics.rag.contract..", "com.begics.rag.domain..",
              "com.begics.rag.model..", "com.begics.rag.service..", "com.begics.rag.improvement..",
              "com.begics.rag.document..", "com.begics.rag.preparation..",
              "com.begics.rag.storage..",
              "com.begics.rag.store..");

  @ArchTest
  static final ArchRule preparationShouldNotDependOnWebSecurityOrLaterStages =
      noClasses().that().resideInAPackage("com.begics.rag.preparation..")
          .should().dependOnClassesThat().resideInAnyPackage(
              "com.begics.rag.api..", "com.begics.rag.security..",
              "com.begics.rag.retrieval..", "com.begics.rag.generation..");

  @ArchTest
  static final ArchRule retrievalShouldNotDependOnPreparationOrGeneration =
      noClasses().that().resideInAPackage("com.begics.rag.retrieval..")
          .should().dependOnClassesThat().resideInAnyPackage(
              "com.begics.rag.preparation..", "com.begics.rag.generation..");

  @ArchTest
  static final ArchRule generationShouldNotDependOnPreparation =
      noClasses().that().resideInAPackage("com.begics.rag.generation..")
          .should().dependOnClassesThat().resideInAPackage("com.begics.rag.preparation..");

  @ArchTest
  static final ArchRule indexingWorkerMustUseTheIndexingTargetPort =
      classes().that().haveFullyQualifiedName(IndexingJobWorker.class.getName())
          .should().dependOnClassesThat().haveFullyQualifiedName(IndexingTarget.class.getName());
}

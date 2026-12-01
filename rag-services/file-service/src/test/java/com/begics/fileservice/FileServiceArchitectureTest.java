package com.begics.fileservice;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;

import com.begics.rag.contract.IndexingTarget;
import com.begics.rag.service.IndexingJobWorker;
import com.tngtech.archunit.core.importer.ImportOption.DoNotIncludeTests;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(packages = "com.begics.rag", importOptions = DoNotIncludeTests.class)
class FileServiceArchitectureTest {
  @ArchTest
  static final ArchRule indexingWorkerMustUseTheSharedTargetPort =
      classes().that().haveFullyQualifiedName(IndexingJobWorker.class.getName())
          .should().dependOnClassesThat().haveFullyQualifiedName(IndexingTarget.class.getName());
}

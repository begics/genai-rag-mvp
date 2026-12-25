package com.begics.rag.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.begics.rag.preparation.scholarly.SafeHttpFetcher;
import org.junit.jupiter.api.Test;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.ObjectMapper;

class CatalogConfigurationTest {
  private final ApplicationContextRunner runner = new ApplicationContextRunner()
      .withInitializer(context -> context.getBeanFactory()
          .setConversionService(ApplicationConversionService.getSharedInstance()))
      .withBean(SafeHttpFetcher.class, () -> mock(SafeHttpFetcher.class))
      .withBean(ObjectMapper.class, ObjectMapper::new)
      .withUserConfiguration(CatalogConfiguration.class);

  @Test
  void nothingIsSentToOutsideCatalogsUnlessTheOperatorTurnsThemOn() {
    runner.run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(CatalogSearchService.class));
  }

  @Test
  void offersEveryCatalogButCourtListenerOnlyWithItsToken() {
    var enabled = runner.withPropertyValues("rag.catalog.enabled=true");
    enabled.run(context -> assertThat(context.getBean(CatalogSearchService.class).available())
        .contains(CatalogSource.ARXIV, CatalogSource.FEDLEX, CatalogSource.WEBPAGE)
        .doesNotContain(CatalogSource.COURTLISTENER).doesNotHaveDuplicates());
    enabled.withPropertyValues("rag.catalog.courtlistener-token=test-token").run(context ->
        assertThat(context.getBean(CatalogSearchService.class).available())
            .containsExactlyInAnyOrder(CatalogSource.values()));
  }
}

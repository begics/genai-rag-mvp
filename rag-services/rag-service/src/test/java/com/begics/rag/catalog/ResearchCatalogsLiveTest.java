package com.begics.rag.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.preparation.scholarly.LiveFetchers;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.json.JsonMapper;

/**
 * Searches the real OpenReview, Hugging Face datasets and swisscovery; opt in with {@code RAG_CATALOG_LIVE=1}. Free and
 * without keys; run after changing one of their connectors, since stub tests cannot tell whether a query still matches.
 */
@EnabledIfEnvironmentVariable(named = "RAG_CATALOG_LIVE", matches = "1")
class ResearchCatalogsLiveTest {
  private static CatalogQuery query(String topic) {
    return new CatalogQuery(topic, "", null, null, 5, 1, null);
  }

  @Test
  void openReviewFindsRetrievalAugmentedGenerationSubmissions() throws Exception {
    try (var fetcher = LiveFetchers.publicInternet()) {
      var results = new OpenReviewConnector(new CatalogHttp(fetcher, JsonMapper.builder().build()),
          URI.create("https://api2.openreview.net/notes/search")).search(query("retrieval augmented generation"));
      assertThat(results).isNotEmpty();
      assertThat(results).allSatisfy(entry -> {
        assertThat(entry.url()).startsWith("https://openreview.net/forum?id=");
        assertThat(entry.title()).isNotBlank();
        assertThat(entry.year()).isBetween(2013, 2100);
      });
      System.out.println("OPENREVIEW " + results.getFirst().title() + " | " + results.getFirst().url());
    }
  }

  @Test
  void huggingFaceListsRetrievalDatasets() throws Exception {
    try (var fetcher = LiveFetchers.publicInternet()) {
      var results = new HuggingFaceDatasetsConnector(new CatalogHttp(fetcher, JsonMapper.builder().build()),
          URI.create("https://huggingface.co/api/datasets")).search(query("retrieval"));
      assertThat(results).isNotEmpty();
      assertThat(results).allSatisfy(entry -> assertThat(entry.url()).startsWith("https://huggingface.co/datasets/"));
      assertThat(results.getFirst().snippet()).contains("downloads");
      System.out.println("HF_DATASETS " + results.getFirst().title() + " | " + results.getFirst().snippet());
    }
  }

  @Test
  void swisscoveryFindsLibraryRecordsWithTitleYearAndLink() throws Exception {
    try (var fetcher = LiveFetchers.publicInternet()) {
      var results = new SwisscoveryConnector(new CatalogHttp(fetcher, JsonMapper.builder().build()),
          URI.create("https://swisscovery.slsp.ch/view/sru/41SLSP_NETWORK")).search(query("information retrieval"));
      assertThat(results).isNotEmpty();
      assertThat(results).allSatisfy(entry -> {
        assertThat(entry.title()).isNotBlank().doesNotEndWith("/");
        assertThat(entry.url()).startsWith("https://swisscovery.slsp.ch/discovery/fulldisplay?docid=alma99");
      });
      assertThat(results).anySatisfy(entry -> assertThat(entry.year()).isNotNull());
      results.forEach(entry -> System.out.println("SWISSCOVERY " + entry.title() + " | " + entry.authors() + " | "
          + entry.year() + " | " + entry.snippet()));
    }
  }
}

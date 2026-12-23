package com.begics.rag.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.preparation.scholarly.LiveFetchers;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.json.JsonMapper;

/** Searches the real Fedlex catalog; opt in with {@code RAG_FEDLEX_LIVE=1}. Fedlex is free; no provider is called. */
@EnabledIfEnvironmentVariable(named = "RAG_FEDLEX_LIVE", matches = "1")
class FedlexCatalogLiveTest {
  @Test
  void findsTheDataProtectionActsInForce() throws Exception {
    try (var fetcher = LiveFetchers.publicInternet()) {
      var http = new CatalogHttp(fetcher, JsonMapper.builder().build());
      var connector = new FedlexConnector(http, URI.create("https://fedlex.data.admin.ch/sparqlendpoint"));

      var acts = connector.search(new CatalogQuery("235.1", "", null, null, 10, 1, null));

      assertThat(acts).isNotEmpty();
      assertThat(acts).extracting(CatalogEntry::id).contains("235.1", "235.11");
      var act = acts.stream().filter(entry -> entry.id().equals("235.1")).findFirst().orElseThrow();
      assertThat(act.title()).contains("25. September 2020");
      assertThat(act.url()).isEqualTo("https://fedlex.data.admin.ch/eli/cc/2022/491");
      assertThat(act.importKind()).isEqualTo(CatalogEntry.ImportKind.TEXT);
      // The 1992 DSG has the same SR number but is no longer in force, so it is not offered.
      assertThat(acts).extracting(CatalogEntry::title).noneMatch(title -> title.contains("19. Juni 1992"));
    }
  }
}

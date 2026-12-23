package com.begics.rag.preparation.scholarly;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.begics.rag.preparation.scholarly.OpenTextSources.Source;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Imports the revDSG (SR 235.1) from the real Fedlex. The stub tests cannot tell whether the SPARQL query matches
 * Fedlex's data, so run this after changing it: {@code RAG_FEDLEX_LIVE=1}. Fedlex is free; no provider is called.
 */
@EnabledIfEnvironmentVariable(named = "RAG_FEDLEX_LIVE", matches = "1")
class FedlexLiveTest {
  @Test
  void importsTheRevisedDataProtectionActInForceNotTheRepealedOne() throws Exception {
    try (var fetcher = LiveFetchers.publicInternet()) {
      var sources = new OpenTextSources(fetcher, JsonMapper.builder().build(), OpenTextSources.Endpoints.production());

      var act = sources.fetch(Source.FEDLEX, "235.1");

      // SR 235.1 also holds the 1992 DSG, which is no longer in force.
      assertThat(act.title()).contains("25. September 2020").contains("Datenschutzgesetz");
      assertThat(act.year()).isEqualTo(2020);
      assertThat(act.url()).isEqualTo("https://fedlex.data.admin.ch/eli/cc/2022/491");
      assertThat(act.extension()).isEqualTo("html");
      String html = new String(act.content(), StandardCharsets.UTF_8);
      assertThat(html).contains("Art. 1").contains("Personendaten");

      assertThatThrownBy(() -> sources.fetch(Source.FEDLEX, "999.99"))
          .isInstanceOf(ResponseStatusException.class).hasMessageContaining("no consolidated HTML act");
    }
  }
}

package com.begics.rag.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.rag.catalog.CatalogEntry;
import com.begics.rag.catalog.CatalogQuery;
import com.begics.rag.catalog.CatalogSearchService;
import com.begics.rag.catalog.CatalogSource;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

class CatalogControllerTest {
  private final CatalogSearchService search = mock(CatalogSearchService.class);

  private MockMvc mvc(CatalogSearchService service) {
    var beans = new StaticListableBeanFactory();
    if (service != null) beans.addBean("catalogSearchService", service);
    return MockMvcBuilders.standaloneSetup(new CatalogController(beans.getBeanProvider(CatalogSearchService.class),
        JsonMapper.builder().build())).setControllerAdvice(new ApiExceptionHandler()).build();
  }

  @Test
  @SuppressWarnings("unchecked")
  void streamsEachCatalogThenTheRankedList() throws Exception {
    var paper = CatalogEntry.of(CatalogSource.ARXIV, "1706.03762", "Attention Is All You Need", List.of("A. Vaswani"), 2017,
        "s", "https://arxiv.org/abs/1706.03762", CatalogEntry.ImportKind.ARXIV, "1706.03762");
    when(search.search(any(), any(), any())).thenAnswer(call -> {
      CatalogSearchService.Listener listener = call.getArgument(2);
      listener.results(CatalogSource.ARXIV, List.of(paper));
      listener.failed(CatalogSource.CROSSREF, "did not answer in time");
      return List.of(paper.ranked(0.09, List.of("OpenAlex")));
    });
    var body = mvc(search).perform(post("/api/catalog/search/stream").contentType(MediaType.APPLICATION_JSON)
            .content("{\"topic\":\"attention\",\"author\":\"Vaswani\",\"yearFrom\":2017,\"sources\":\"scientific\",\"limit\":6,\"page\":2}"))
        .andExpect(status().isOk())
        .andReturn().getResponse();
    assertThat(body.getContentType()).startsWith("text/event-stream");
    assertThat(body.getHeader("X-Accel-Buffering")).isEqualTo("no");
    String events = body.getContentAsString();
    assertThat(events).contains("event: results\ndata: {").contains("\"sourceLabel\":\"arXiv\"")
        .contains("\"importKind\":\"ARXIV\"").contains("event: failed\ndata: {")
        .contains("\"reason\":\"did not answer in time\"").contains("event: done\ndata: {")
        .contains("\"alsoIn\":[\"OpenAlex\"]").contains("\"fullText\":true");
    assertThat(events.indexOf("event: done")).isGreaterThan(events.indexOf("event: failed"));
    ArgumentCaptor<List<CatalogSource>> sources = ArgumentCaptor.forClass(List.class);
    ArgumentCaptor<CatalogQuery> query = ArgumentCaptor.forClass(CatalogQuery.class);
    verify(search).search(sources.capture(), query.capture(), any());
    assertThat(sources.getValue()).isEqualTo(CatalogSource.forChoice("scientific"));
    assertThat(query.getValue().limit()).isEqualTo(6);
    assertThat(query.getValue().page()).isEqualTo(2);
    assertThat(query.getValue().author()).isEqualTo("Vaswani");
  }

  @Test
  void automaticAsksTheTopicsFieldAndNamesIt() throws Exception {
    when(search.search(any(), any(), any())).thenReturn(List.of());
    when(search.available()).thenReturn(List.of(CatalogSource.EUR_LEX, CatalogSource.WIKIPEDIA,
        CatalogSource.INTERNET_ARCHIVE));

    String events = mvc(search).perform(post("/api/catalog/search/stream").contentType(MediaType.APPLICATION_JSON)
            .content("{\"topic\":\"GDPR fines\",\"sources\":\"auto\"}"))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

    verify(search).search(eq(com.begics.rag.catalog.CatalogRoute.LEGAL.sources()), any(), any());
    // CourtListener is part of the field but not offered without a token, so it is not named as asked.
    assertThat(events).contains("\"asked\":[\"EUR-Lex\",\"Wikipedia\",\"Internet Archive\"]")
        .contains("\"route\":\"Legal\"");
  }

  @Test
  void aWebpageAddressAloneSearchesThatPage() throws Exception {
    when(search.search(any(), any(), any())).thenReturn(List.of());
    mvc(search).perform(post("/api/catalog/search/stream").contentType(MediaType.APPLICATION_JSON)
        .content("{\"siteUrl\":\"https://course.example/\"}")).andExpect(status().isOk());
    verify(search).search(eq(List.of(CatalogSource.WEBPAGE)), any(), any());
  }

  @Test
  void invalidSearchesAreRejectedBeforeAnyCatalogIsAsked() throws Exception {
    var mvc = mvc(search);
    for (String bad : List.of("{\"topic\":\"\"}", "{\"topic\":\"x\",\"limit\":50}", "{\"topic\":\"x\",\"sources\":\"everything\"}",
        "{\"topic\":\"x\",\"yearFrom\":2020,\"yearTo\":2010}", "{\"topic\":\"x\",\"sources\":\"webpage\"}",
        "{\"sources\":\"arxiv\",\"siteUrl\":\"https://course.example/\"}", "{\"topic\":\"x\",\"sources\":\"arxiv,\"}",
        "{\"topic\":\"x\",\"siteUrl\":\"http://insecure.example\"}", "{\"topic\":\"x\",\"siteUrl\":\"https://bad host\"}")) {
      mvc.perform(post("/api/catalog/search/stream").contentType(MediaType.APPLICATION_JSON).content(bad))
          .andExpect(status().isBadRequest());
    }
    verifyNoInteractions(search);
  }

  @Test
  void withoutCatalogSearchEnabledTheRouteIsNotFound() throws Exception {
    mvc(null).perform(post("/api/catalog/search/stream").contentType(MediaType.APPLICATION_JSON).content("{\"topic\":\"x\"}"))
        .andExpect(status().isNotFound());
  }
}

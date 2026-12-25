package com.begics.rag.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

class CatalogSearchServiceTest {
  private static CatalogEntry entry(CatalogSource source, String title, Integer year, CatalogEntry.ImportKind kind, String id) {
    return CatalogEntry.of(source, title, title, List.of(), year, "", "https://x.example/" + title.hashCode(), kind, id);
  }

  private static CatalogConnector connector(CatalogSource source, CatalogQueryHandler handler) {
    return new CatalogConnector() {
      @Override
      public CatalogSource source() {
        return source;
      }

      @Override
      public List<CatalogEntry> search(CatalogQuery query) throws Exception {
        return handler.handle(query);
      }
    };
  }

  interface CatalogQueryHandler {
    List<CatalogEntry> handle(CatalogQuery query) throws Exception;
  }

  private final List<String> events = new CopyOnWriteArrayList<>();
  private final CatalogSearchService.Listener listener = new CatalogSearchService.Listener() {
    @Override
    public void results(CatalogSource source, List<CatalogEntry> entries) {
      events.add("results " + source + " " + entries.size());
    }

    @Override
    public void failed(CatalogSource source, String reason) {
      events.add("failed " + source + " " + reason);
    }
  };

  private static CatalogQuery query(int page) {
    return new CatalogQuery("attention", "", 2015, 2020, 2, page, null);
  }

  @Test
  void eachCatalogIsReportedAndOneFailureOrSlowCatalogDoesNotStopTheOthers() {
    var service = new CatalogSearchService(List.of(
        connector(CatalogSource.ARXIV, q -> List.of(entry(CatalogSource.ARXIV, "Attention is all you need", 2017,
            CatalogEntry.ImportKind.ARXIV, "1706.03762"))),
        connector(CatalogSource.CROSSREF, q -> { throw new CatalogHttp.CatalogUnavailableException("answered with status 503"); }),
        connector(CatalogSource.DOAJ, q -> { throw new IllegalStateException("parser blew up"); }),
        connector(CatalogSource.OPENALEX, q -> { Thread.sleep(5_000); return List.of(); })),
        Duration.ofMillis(500));
    long started = System.nanoTime();
    var ranked = service.search(List.of(CatalogSource.ARXIV, CatalogSource.CROSSREF, CatalogSource.DOAJ, CatalogSource.OPENALEX),
        query(1), listener);
    assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
    assertThat(events).containsExactlyInAnyOrder("results ARXIV 1", "failed CROSSREF answered with status 503",
        "failed DOAJ could not be read", "failed OPENALEX did not answer in time");
    assertThat(ranked).hasSize(1);
  }

  @Test
  void resultsOutsideTheYearsAreDroppedAndEachCatalogKeepsTheLimit() {
    var service = new CatalogSearchService(List.of(connector(CatalogSource.CROSSREF, q -> List.of(
        entry(CatalogSource.CROSSREF, "In range first", 2016, CatalogEntry.ImportKind.DOI, "10.1/a"),
        entry(CatalogSource.CROSSREF, "Too old a work", 1999, CatalogEntry.ImportKind.DOI, "10.1/b"),
        entry(CatalogSource.CROSSREF, "Unknown year work", null, CatalogEntry.ImportKind.DOI, "10.1/c"),
        entry(CatalogSource.CROSSREF, "In range second", 2020, CatalogEntry.ImportKind.DOI, "10.1/d"),
        entry(CatalogSource.CROSSREF, "In range third", 2018, CatalogEntry.ImportKind.DOI, "10.1/e")))), Duration.ofSeconds(2));
    var ranked = service.search(List.of(CatalogSource.CROSSREF), query(1), listener);
    assertThat(ranked).extracting(CatalogEntry::title).containsExactly("In range first", "In range second");
  }

  @Test
  void theWebpageNeedsAnAddressAndOnePageCatalogsAreNotAskedForLaterPages() {
    Map<CatalogSource, Integer> calls = new ConcurrentHashMap<>();
    CatalogQueryHandler count = q -> List.of();
    var service = new CatalogSearchService(List.of(
        connector(CatalogSource.WEBPAGE, q -> { calls.merge(CatalogSource.WEBPAGE, 1, Integer::sum); return List.of(); }),
        connector(CatalogSource.OPEN_LIBRARY, q -> { calls.merge(CatalogSource.OPEN_LIBRARY, 1, Integer::sum); return List.of(); }),
        connector(CatalogSource.CROSSREF, q -> { calls.merge(CatalogSource.CROSSREF, 1, Integer::sum); return List.of(); })),
        Duration.ofSeconds(2));
    service.search(List.of(CatalogSource.WEBPAGE, CatalogSource.OPEN_LIBRARY, CatalogSource.CROSSREF), query(2), listener);
    assertThat(calls).containsOnlyKeys(CatalogSource.CROSSREF);
    assertThat(service.available()).hasSize(3);
  }

  @Test
  void theSameWorkFromSeveralCatalogsBecomesOneRankedEntryThatPrefersAnImport() {
    var crossrefFirst = entry(CatalogSource.CROSSREF, "Deep learning", 2015, CatalogEntry.ImportKind.DOI, "10.1038/NATURE14539");
    var crossrefSecond = entry(CatalogSource.CROSSREF, "Something else entirely", 2015, CatalogEntry.ImportKind.DOI, "10.1/z");
    var openAlex = entry(CatalogSource.OPENALEX, "Deep learning", 2015, CatalogEntry.ImportKind.DOI, "10.1038/nature14539");
    var gutenbergLink = CatalogEntry.of(CatalogSource.WIKIPEDIA, "Deep learning", "Deep   Learning!", List.of("W"), 2015, "s",
        "https://en.wikipedia.org/wiki/Deep_learning", CatalogEntry.ImportKind.NONE, null);
    var ranked = CatalogRanker.rank(List.of(List.of(crossrefFirst, crossrefSecond), List.of(openAlex), List.of(gutenbergLink)));
    assertThat(ranked).hasSize(2);
    var top = ranked.getFirst();
    assertThat(top.importId()).isEqualToIgnoringCase("10.1038/nature14539");
    assertThat(top.alsoIn()).containsExactlyInAnyOrder("OpenAlex", "Wikipedia");
    assertThat(top.authors()).containsExactly("W");
    assertThat(top.score()).isEqualTo(Math.round((3.0 / (CatalogRanker.RRF_K + 1)) * 10_000) / 10_000.0);
    assertThat(ranked.get(1).title()).isEqualTo("Something else entirely");
  }

  @Test
  void theSameDoiOrArxivIdMergesEvenWhenTheTitlesDiffer() {
    var crossref = entry(CatalogSource.CROSSREF, "Deep learning", 2015, CatalogEntry.ImportKind.DOI, "10.1038/NATURE14539");
    var openAlex = entry(CatalogSource.OPENALEX, "Deep learning (review article)", 2015, CatalogEntry.ImportKind.DOI, "10.1038/nature14539");
    var arxiv = entry(CatalogSource.ARXIV, "Attention is all you need", 2017, CatalogEntry.ImportKind.ARXIV, "1706.03762");
    var hf = entry(CatalogSource.HUGGING_FACE, "Transformer paper", 2017, CatalogEntry.ImportKind.ARXIV, "1706.03762");
    var ranked = CatalogRanker.rank(List.of(List.of(crossref, arxiv), List.of(openAlex, hf)));
    assertThat(ranked).hasSize(2);
    assertThat(ranked).extracting(CatalogEntry::alsoIn).containsExactlyInAnyOrder(List.of("OpenAlex"), List.of("Hugging Face Papers"));
  }

  @Test
  void aLinkOnlyEntryGivesWayToAnImportableOneForTheSameWork() {
    var link = CatalogEntry.of(CatalogSource.OPEN_LIBRARY, "o", "A long enough title", List.of(), 2001, "",
        "https://openlibrary.org/works/OL1W", CatalogEntry.ImportKind.NONE, null);
    var paper = entry(CatalogSource.CROSSREF, "A long enough title", 2001, CatalogEntry.ImportKind.DOI, "10.1/x");
    var ranked = CatalogRanker.rank(List.of(List.of(link), List.of(paper)));
    assertThat(ranked.getFirst().source()).isEqualTo(CatalogSource.CROSSREF);
    assertThat(ranked.getFirst().alsoIn()).containsExactly("Open Library");
  }

  @Test
  void queriesAreCheckedAndCleaned() {
    var q = new CatalogQuery("  deep\tlearning  ", " LeCun ", 2010, 2020, 10, 20, null);
    assertThat(q.topic()).isEqualTo("deep learning");
    assertThat(q.combined()).isEqualTo("deep learning LeCun");
    assertThat(q.offset()).isEqualTo(190);
    assertThat(q.terms()).containsExactly("deep", "learning", "lecun");
    assertThat(q.inYears(2015)).isTrue();
    assertThat(q.inYears(2021)).isFalse();
    assertThat(q.inYears(null)).isFalse();
    assertThat(new CatalogQuery("x", "", null, null, 1, 1, null).inYears(null)).isTrue();
    for (Runnable bad : List.<Runnable>of(
        () -> new CatalogQuery(" ", "", null, null, 4, 1, null),
        () -> new CatalogQuery("x", "", null, null, 0, 1, null),
        () -> new CatalogQuery("x", "", null, null, 11, 1, null),
        () -> new CatalogQuery("x", "", null, null, 4, 21, null),
        () -> new CatalogQuery("x", "", 2020, 2010, 4, 1, null),
        () -> new CatalogQuery("x", "", 99, null, 4, 1, null),
        () -> new CatalogQuery("x", "", null, 3000, 4, 1, null),
        () -> new CatalogQuery("x".repeat(301), "", null, null, 4, 1, null),
        () -> new CatalogQuery("x", "", null, null, 4, 1, URI.create("http://site.example")),
        () -> new CatalogQuery("x", "", null, null, 4, 1, URI.create("https://user@site.example")))) {
      assertThatThrownBy(bad::run).isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void entriesAreCleanedAndNeedATitleAndAnHttpsLink() {
    var e = CatalogEntry.of(CatalogSource.CROSSREF, null, "<b>Bold</b> &amp; \u0007 title", List.of("A", " ", "<i>B</i>"), 2000,
        "x".repeat(500), "https://x.example", CatalogEntry.ImportKind.DOI, " ");
    assertThat(e.title()).isEqualTo("Bold & title");
    assertThat(e.authors()).containsExactly("A", "B");
    assertThat(e.snippet()).hasSize(401).endsWith("…");
    assertThat(e.importKind()).isEqualTo(CatalogEntry.ImportKind.NONE);
    assertThat(e.importId()).isNull();
    assertThat(e.id()).isEmpty();
    assertThatThrownBy(() -> CatalogEntry.of(CatalogSource.CROSSREF, "i", " ", List.of(), null, "", "https://x.example",
        CatalogEntry.ImportKind.NONE, null)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> CatalogEntry.of(CatalogSource.CROSSREF, "i", "t", List.of(), null, "", "http://x.example",
        CatalogEntry.ImportKind.NONE, null)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void formChoicesNameGroupsAllOrOneSource() {
    assertThat(CatalogSource.forChoice(null)).allMatch(s -> s.group() == CatalogSource.Group.SCIENTIFIC).hasSize(10)
        .contains(CatalogSource.ZENODO, CatalogSource.OPENREVIEW, CatalogSource.HF_DATASETS);
    assertThat(CatalogSource.forChoice("books")).contains(CatalogSource.SWISSCOVERY);
    // Retrieval and RAG research spans groups: papers, reviewed submissions, datasets and code.
    assertThat(CatalogSource.forChoice("rag_ir")).containsExactly(CatalogSource.ARXIV, CatalogSource.OPENREVIEW,
        CatalogSource.SEMANTIC_SCHOLAR, CatalogSource.HUGGING_FACE, CatalogSource.HF_DATASETS, CatalogSource.GITHUB);
    assertThat(CatalogSource.forChoice("theses")).containsExactly(CatalogSource.OPENALEX_THESES, CatalogSource.HAL_THESES);
    assertThat(CatalogSource.forChoice("legal")).containsExactly(CatalogSource.EUR_LEX, CatalogSource.FEDLEX,
        CatalogSource.COURTLISTENER);
    assertThat(CatalogSource.forChoice("biomed")).containsExactly(CatalogSource.CLINICAL_TRIALS, CatalogSource.OPENFDA);
    assertThat(CatalogSource.forChoice("finance")).containsExactly(CatalogSource.SEC_EDGAR);
    assertThat(CatalogSource.forChoice("security")).containsExactly(CatalogSource.NVD);
    assertThat(CatalogSource.forChoice("code")).containsExactly(CatalogSource.GITHUB, CatalogSource.STACK_OVERFLOW,
        CatalogSource.MAVEN_CENTRAL, CatalogSource.HACKER_NEWS);
    assertThat(CatalogSource.forChoice("all")).hasSize(31).doesNotContain(CatalogSource.WEBPAGE);
    assertThat(CatalogSource.forChoice("gutenberg")).containsExactly(CatalogSource.GUTENBERG);
    assertThat(CatalogSource.forChoice("hacker_news")).containsExactly(CatalogSource.HACKER_NEWS);
    assertThat(CatalogSource.forChoice("arxiv, hacker_news,arxiv"))
        .containsExactly(CatalogSource.ARXIV, CatalogSource.HACKER_NEWS);
    assertThatThrownBy(() -> CatalogSource.forChoice("arxiv,books")).isInstanceOf(IllegalArgumentException.class);
    assertThat(CatalogSource.values()).hasSize(32);
    assertThatThrownBy(() -> CatalogSource.forChoice("everything")).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void everyCatalogChoiceInTheLibraryFormIsOneTheServerAccepts() throws Exception {
    String page = java.nio.file.Files.readString(
        java.nio.file.Path.of("../../frontend-service/public/files.html"), java.nio.charset.StandardCharsets.UTF_8);
    var options = java.util.regex.Pattern
        .compile("data-catalog-group=\"([a-z_]+)\"|name=\"catalog-source\" value=\"([a-z_]+)\"").matcher(page).results()
        .map(match -> match.group(1) != null ? match.group(1) : match.group(2)).toList();
    assertThat(options).hasSize(11 + 31);
    assertThat(options).contains("rag_ir", "openreview", "hf_datasets", "swisscovery");
    // "auto" is resolved by CatalogRoute; every other choice names a group, a curated list or one source.
    options.stream().filter(choice -> !"auto".equals(choice))
        .forEach(choice -> assertThat(CatalogSource.forChoice(choice)).as(choice).isNotEmpty());
  }

  @Test
  void automaticChoosesCatalogsByTheTopicsField() {
    java.util.function.Function<String, CatalogRoute> route =
        topic -> CatalogRoute.of(new CatalogQuery(topic, "", null, null, 4, 1, null));
    assertThat(route.apply("Tesla 10-K annual report revenue")).isEqualTo(CatalogRoute.FINANCE);
    assertThat(route.apply("GDPR fines by the CJEU")).isEqualTo(CatalogRoute.LEGAL);
    assertThat(route.apply("Urteil zur DSGVO")).isEqualTo(CatalogRoute.LEGAL);
    assertThat(route.apply("revDSG Datenschutz")).isEqualTo(CatalogRoute.LEGAL);
    assertThat(route.apply("log4j remote code CVE")).isEqualTo(CatalogRoute.SECURITY);
    assertThat(route.apply("PhD dissertation on glaciers")).isEqualTo(CatalogRoute.THESES);
    assertThat(route.apply("Spring Boot exception in Kubernetes")).isEqualTo(CatalogRoute.CODE);
    assertThat(route.apply("insulin trial for type 2 diabetes")).isEqualTo(CatalogRoute.BIOMED);
    assertThat(route.apply("attention in neural networks")).isEqualTo(CatalogRoute.SCIENTIFIC);
    assertThat(route.apply("retrieval-augmented generation with rerankers")).isEqualTo(CatalogRoute.RAG_IR);
    assertThat(route.apply("BM25 against dense retrieval on BEIR")).isEqualTo(CatalogRoute.RAG_IR);
    assertThat(route.apply("RAG evaluation")).isEqualTo(CatalogRoute.RAG_IR);
    // Whole words only: "ragged" and "storage" are not "rag".
    assertThat(route.apply("ragged arrays in storage")).isEqualTo(CatalogRoute.SCIENTIFIC);
    assertThat(CatalogRoute.RAG_IR.sources()).isEqualTo(CatalogSource.forChoice("rag_ir"));
    // Whole words only: "secure" is not "sec", "courtesy" is not "court".
    assertThat(route.apply("secure courtesy messages")).isEqualTo(CatalogRoute.SCIENTIFIC);
    assertThat(CatalogRoute.LEGAL.sources()).contains(CatalogSource.EUR_LEX, CatalogSource.FEDLEX,
        CatalogSource.COURTLISTENER);
    assertThat(CatalogRoute.SCIENTIFIC.sources()).contains(CatalogSource.ZENODO).doesNotContain(CatalogSource.WEBPAGE);
    assertThat(CatalogRoute.BIOMED.label()).isEqualTo("Biomedical");
  }

  @Test
  void sourcesWithoutYearsAreNotHiddenByAYearRange() throws Exception {
    CatalogConnector wikidata = new CatalogConnector() {
      @Override
      public CatalogSource source() {
        return CatalogSource.WIKIDATA;
      }

      @Override
      public java.util.List<CatalogEntry> search(CatalogQuery query) {
        return java.util.List.of(CatalogEntry.of(CatalogSource.WIKIDATA, "Q1", "Universe (Q1)", java.util.List.of(), null,
            "", "https://www.wikidata.org/wiki/Q1", CatalogEntry.ImportKind.NONE, null));
      }
    };
    var service = new CatalogSearchService(java.util.List.of(wikidata), Duration.ofSeconds(2));
    var listener = new CatalogSearchService.Listener() {
      @Override
      public void results(CatalogSource source, java.util.List<CatalogEntry> entries) {}

      @Override
      public void failed(CatalogSource source, String reason) {}
    };

    assertThat(service.search(java.util.List.of(CatalogSource.WIKIDATA),
        new CatalogQuery("universe", "", 2000, 2001, 4, 1, null), listener)).hasSize(1);
  }

  @Test
  void requestSpacingWaitsForItsTurnButRefusesALongWait() {
    var spacing = new RequestSpacing(Duration.ofMillis(200), Duration.ofMillis(300));
    long started = System.nanoTime();
    spacing.await();
    spacing.await();
    assertThat(Duration.ofNanos(System.nanoTime() - started)).isGreaterThanOrEqualTo(Duration.ofMillis(150));
    var impatient = new RequestSpacing(Duration.ofMillis(500), Duration.ofMillis(100));
    impatient.await();
    assertThatThrownBy(impatient::await).isInstanceOf(CatalogHttp.CatalogUnavailableException.class);
  }

  @Test
  void helpersFindDoisYearsAndHttpsLinks() {
    assertThat(Connectors.doi("https://doi.org/10.1038/nature14539.")).isEqualTo("10.1038/nature14539");
    assertThat(Connectors.doi("no doi")).isNull();
    assertThat(Connectors.doi(null)).isNull();
    assertThat(Connectors.year("published 2019-05-01")).isEqualTo(2019);
    assertThat(Connectors.year("n.d.")).isNull();
    assertThat(Connectors.https("http://x.example")).isNull();
    assertThat(Connectors.https("https://u@x.example")).isNull();
    assertThat(Connectors.https("not a uri %%")).isNull();
    assertThat(Connectors.firstHttps(null, "ftp://x", "https://ok.example")).isEqualTo("https://ok.example");
    assertThat(Connectors.firstHttps((String) null)).isNull();
  }
}

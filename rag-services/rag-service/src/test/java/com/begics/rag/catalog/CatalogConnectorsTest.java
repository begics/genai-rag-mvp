package com.begics.rag.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Each connector against a fixture in the catalog's real response shape. */
class CatalogConnectorsTest {
  private static CatalogQuery query(String topic, String author, Integer from, Integer to) {
    return new CatalogQuery(topic, author, from, to, 4, 1, null);
  }

  private static final CatalogQuery TOPIC = query("attention transformer", "", null, null);

  @Test
  void arxivSearchesWithFieldsAndYearsAndImportsByArxivId() {
    var http = new FakeHttp("""
        <feed xmlns="http://www.w3.org/2005/Atom"><entry><id>http://arxiv.org/abs/1706.03762v7</id>
        <title>Attention Is All You Need</title><summary>The dominant sequence models</summary>
        <author><name>Ashish Vaswani</name></author></entry></feed>""");
    var entries = new ArxivConnector(http, URI.create("https://export.arxiv.org/api/query"),
        new RequestSpacing(Duration.ZERO, Duration.ofSeconds(1))).search(query("attention", "Vaswani", 2017, 2018));
    assertThat(http.last()).contains("all:\"attention\" AND au:\"Vaswani\" AND submittedDate:[201701010000 TO 201812312359]")
        .contains("start=0&max_results=4");
    var paper = entries.getFirst();
    assertThat(paper.importKind()).isEqualTo(CatalogEntry.ImportKind.ARXIV);
    assertThat(paper.importId()).isEqualTo("1706.03762");
    assertThat(paper.url()).isEqualTo("https://arxiv.org/abs/1706.03762");
    assertThat(paper.year()).isEqualTo(2017);
    assertThat(paper.snippet()).isEqualTo("The dominant sequence models");
  }

  @Test
  void openAlexFiltersOpenAccessOrDissertationsAndImportsByDoi() {
    var http = new FakeHttp("""
        {"results":[{"id":"https://openalex.org/W1","display_name":"Deep <i>learning</i>","publication_year":2015,
          "doi":"https://doi.org/10.1038/nature14539","authorships":[{"author":{"display_name":"Yann LeCun"}}],
          "primary_location":{"landing_page_url":"https://www.nature.com/articles/nature14539"}},
         {"id":"https://openalex.org/W2","display_name":"No DOI","publication_year":2020,"doi":null,"authorships":[],
          "primary_location":{"landing_page_url":"http://insecure.example/x"},"open_access":{"oa_url":"https://repo.example/x.pdf"}}]}""");
    var works = new OpenAlexConnector(http, URI.create("https://api.openalex.org/works"), false)
        .search(new CatalogQuery("deep learning", "LeCun", 2010, 2020, 4, 2, null));
    assertThat(http.last()).contains("filter=is_oa:true,from_publication_date:2010-01-01,to_publication_date:2020-12-31,"
        + "raw_author_name.search:LeCun").contains("search=deep learning").contains("per-page=4&page=2");
    assertThat(works.getFirst().title()).isEqualTo("Deep learning");
    assertThat(works.getFirst().importId()).isEqualTo("10.1038/nature14539");
    assertThat(works.getFirst().url()).isEqualTo("https://doi.org/10.1038/nature14539");
    assertThat(works.get(1).importKind()).isEqualTo(CatalogEntry.ImportKind.NONE);
    assertThat(works.get(1).url()).isEqualTo("https://repo.example/x.pdf");

    var theses = new OpenAlexConnector(http, URI.create("https://api.openalex.org/works"), true);
    assertThat(theses.source()).isEqualTo(CatalogSource.OPENALEX_THESES);
    theses.search(TOPIC);
    assertThat(http.last()).contains("filter=type:dissertation");
  }

  @Test
  void crossrefBuildsNamesAndYearsAndSkipsItemsWithoutDoi() {
    var http = new FakeHttp("""
        {"message":{"items":[{"DOI":"10.1000/abc","title":["A study"],"author":[{"given":"Ada","family":"Lovelace"},
          {"name":"The Consortium"}],"issued":{"date-parts":[[2019,5]]},"abstract":"<jats:p>Findings</jats:p>"},
          {"title":["No DOI"]}]}}""");
    var items = new CrossrefConnector(http, URI.create("https://api.crossref.org/works")).search(query("study", "Lovelace", 2018, null));
    assertThat(http.last()).contains("query.bibliographic=study").contains("query.author=Lovelace")
        .contains("filter=from-pub-date:2018");
    assertThat(items).hasSize(1);
    assertThat(items.getFirst().authors()).containsExactly("Ada Lovelace", "The Consortium");
    assertThat(items.getFirst().year()).isEqualTo(2019);
    assertThat(items.getFirst().snippet()).isEqualTo("Findings");
  }

  @Test
  void doajPrefersTheFullTextLinkAndImportsByDoi() {
    var http = new FakeHttp("""
        {"results":[{"id":"abc123","bibjson":{"title":"Open study","year":"2026","author":[{"name":"S. One"}],
          "identifier":[{"id":"10.1186/x1","type":"doi"},{"id":"1866-8887","type":"eissn"}],
          "link":[{"type":"fulltext","url":"https://journal.example/x1"}],"abstract":"An abstract"}}]}""");
    var items = new DoajConnector(http, URI.create("https://doaj.org/api/search/articles")).search(TOPIC);
    assertThat(http.asked.getLast().toString()).contains("/articles/attention%20transformer?page=1&pageSize=4");
    assertThat(items.getFirst().url()).isEqualTo("https://journal.example/x1");
    assertThat(items.getFirst().importId()).isEqualTo("10.1186/x1");
    assertThat(items.getFirst().year()).isEqualTo(2026);
  }

  @Test
  void europePmcLinksToTheArticleAndOffersOnlyTheFirstPage() {
    var http = new FakeHttp("""
        {"resultList":{"result":[{"id":"42955684","source":"MED","doi":"10.1007/x_17","title":"RNA transformers.",
          "authorString":"Ramachandran A, Vaddanam TS.","pubYear":"2027"},{"id":"../../x","source":"MED","title":"bad"}]}}""");
    var connector = new EuropePmcConnector(http, URI.create("https://www.ebi.ac.uk/europepmc/webservices/rest/search"));
    var items = connector.search(query("rna", "Ramachandran", 2020, 2027));
    assertThat(http.last()).contains("query=(rna) AND AUTH:\"Ramachandran\" AND PUB_YEAR:[2020 TO 2027]");
    assertThat(items).hasSize(1);
    assertThat(items.getFirst().url()).isEqualTo("https://europepmc.org/article/MED/42955684");
    assertThat(items.getFirst().authors()).containsExactly("Ramachandran A", "Vaddanam TS");
    assertThat(connector.search(new CatalogQuery("rna", "", null, null, 4, 2, null))).isEmpty();
  }

  @Test
  void semanticScholarImportsByArxivIdBeforeDoi() {
    var http = new FakeHttp("""
        {"data":[{"paperId":"p1","title":"With arXiv","url":"https://www.semanticscholar.org/paper/p1","year":2017,
          "authors":[{"name":"A. B."}],"externalIds":{"ArXiv":"1706.03762","DOI":"10.5555/x"}},
         {"paperId":"p2","title":"Only DOI","url":"https://www.semanticscholar.org/paper/p2","year":2019,
          "externalIds":{"DOI":"10.5555/y"}}]}""");
    var items = new SemanticScholarConnector(http, URI.create("https://api.semanticscholar.org/graph/v1/paper/search"))
        .search(query("attention", "", 2016, 2020));
    assertThat(http.last()).contains("&year=2016-2020").contains("offset=0");
    assertThat(items.get(0).importKind()).isEqualTo(CatalogEntry.ImportKind.ARXIV);
    assertThat(items.get(1).importKind()).isEqualTo(CatalogEntry.ImportKind.DOI);
    assertThat(items.get(1).importId()).isEqualTo("10.5555/y");
  }

  @Test
  void huggingFacePapersAreArxivPapers() {
    var http = new FakeHttp("""
        [{"paper":{"id":"2004.05150","title":"Longformer","summary":"Long documents","publishedAt":"2020-04-10T17:54:09.000Z",
          "authors":[{"name":"Iz Beltagy"}]}},{"paper":{"id":"not-an-id","title":"skip"}}]""");
    var items = new HuggingFaceConnector(http, URI.create("https://huggingface.co/api/papers/search")).search(TOPIC);
    assertThat(items).hasSize(1);
    assertThat(items.getFirst().importId()).isEqualTo("2004.05150");
    assertThat(items.getFirst().url()).isEqualTo("https://huggingface.co/papers/2004.05150");
    assertThat(items.getFirst().year()).isEqualTo(2020);
  }

  @Test
  void halThesesFilterByTypeAuthorAndYears() {
    var http = new FakeHttp("""
        {"response":{"docs":[{"title_s":["Une thèse"],"authFullName_s":["Marie Curie"],"producedDateY_i":2021,
          "uri_s":"https://theses.hal.science/tel-1","halId_s":"tel-1","abstract_s":["Résumé"]}]}}""");
    var items = new HalThesesConnector(http, URI.create("https://api.archives-ouvertes.fr/search/"))
        .search(new CatalogQuery("physique", "Curie", 2020, 2022, 4, 2, null));
    assertThat(http.last()).contains("fq=docType_s:THESE").contains("authFullName_t:\"Curie\"")
        .contains("producedDateY_i:[2020 TO 2022]").contains("rows=4&start=4");
    assertThat(items.getFirst().importKind()).isEqualTo(CatalogEntry.ImportKind.NONE);
    assertThat(items.getFirst().title()).isEqualTo("Une thèse");
  }

  @Test
  void gutenbergListsOnlyCopyrightFreeBooksAndImportsThemAsText() {
    var http = new FakeHttp("""
        {"results":[{"id":120,"title":"Treasure Island","copyright":false,"authors":[{"name":"Stevenson, Robert Louis","death_year":1894}]},
          {"id":121,"title":"Restricted","copyright":true,"authors":[]}]}""");
    var items = new GutenbergConnector(http, URI.create("https://gutendex.com/books/")).search(query("treasure", "", null, null));
    assertThat(http.last()).contains("copyright=false&search=treasure");
    assertThat(items).hasSize(1);
    assertThat(items.getFirst().url()).isEqualTo("https://www.gutenberg.org/ebooks/120");
    assertThat(items.getFirst().importKind()).isEqualTo(CatalogEntry.ImportKind.TEXT);
    assertThat(items.getFirst().importId()).isEqualTo("120");
    assertThat(items.getFirst().snippet()).contains("author died 1894");
  }

  @Test
  void internetArchiveShowsTheStatedLicence() {
    var http = new FakeHttp("""
        {"response":{"docs":[{"identifier":"book_1","title":"Old book","creator":["A. Writer"],"year":"1901",
          "licenseurl":"https://creativecommons.org/publicdomain/mark/1.0/","description":"Scanned"},
          {"identifier":"bad id!","title":"skip"},
          {"identifier":"book_2","title":"Rights reserved","year":"1905","licenseurl":"https://example.org/rights"}]}}""");
    var items = new InternetArchiveConnector(http, URI.create("https://archive.org/advancedsearch.php"))
        .search(query("old", "Writer", 1900, 1910));
    assertThat(http.last()).contains("q=(old) AND creator:(Writer) AND mediatype:texts AND year:[1900 TO 1910]");
    assertThat(items).hasSize(2);
    assertThat(items.getFirst().snippet()).startsWith("Licence: https://creativecommons.org/publicdomain/mark/1.0/.");
    assertThat(items.getFirst().url()).isEqualTo("https://archive.org/details/book_1");
    assertThat(items.getFirst().importKind()).isEqualTo(CatalogEntry.ImportKind.TEXT);
    assertThat(items.getFirst().importId()).isEqualTo("book_1");
    assertThat(items.get(1).importKind()).isEqualTo(CatalogEntry.ImportKind.NONE);
  }

  @Test
  void openLibraryAndLibriVoxAreLinksAndLibriVoxNotFoundIsEmpty() {
    var library = new FakeHttp("""
        {"docs":[{"key":"/works/OL1W","title":"Emma","author_name":["Jane Austen"],"first_publish_year":1815,"ebook_access":"public"}]}""");
    var books = new OpenLibraryConnector(library, URI.create("https://openlibrary.org/search.json")).search(query("emma", "Austen", null, null));
    assertThat(library.last()).contains("q=emma").contains("author=Austen");
    assertThat(books.getFirst().url()).isEqualTo("https://openlibrary.org/works/OL1W");
    assertThat(books.getFirst().snippet()).isEqualTo("E-book access: public.");

    var audio = new FakeHttp("""
        {"books":[{"id":"1","title":"Treasure Island","copyright_year":"1883","totaltime":"7:11:00",
          "url_librivox":"https://librivox.org/treasure-island/","authors":[{"first_name":"Robert Louis","last_name":"Stevenson"}]}]}""");
    var found = new LibriVoxConnector(audio, URI.create("https://librivox.org/api/feed/audiobooks")).search(query("treasure", "", null, null));
    assertThat(audio.last()).contains("title=^treasure");
    assertThat(found.getFirst().authors()).containsExactly("Robert Louis Stevenson");
    assertThat(new LibriVoxConnector(new FakeHttp(uri -> null), URI.create("https://librivox.org/api/feed/audiobooks"))
        .search(query("nothing", "", null, null))).isEmpty();
    assertThat(new LibriVoxConnector(audio, URI.create("https://librivox.org/api/feed/audiobooks"))
        .search(query("", "Someone", null, null))).isEmpty();
  }

  @Test
  void wikiPagesAreLinkedByTitleAndSnippetMarkupIsRemoved() {
    var http = new FakeHttp("""
        {"query":{"search":[{"title":"Attention (machine learning)","snippet":"In <span class=\\"searchmatch\\">attention</span> models"}]}}""");
    var items = new WikiConnector(http, URI.create("https://en.wikipedia.org"), CatalogSource.WIKIPEDIA).search(TOPIC);
    assertThat(items.getFirst().url()).isEqualTo("https://en.wikipedia.org/wiki/Attention_%28machine_learning%29");
    assertThat(items.getFirst().snippet()).isEqualTo("In attention models");
    assertThat(http.last()).contains("srsearch=attention transformer&srlimit=4&sroffset=0");
  }

  @Test
  void gitHubUsesTheUserQualifierOnlyForAValidLogin() {
    var http = new FakeHttp("""
        {"items":[{"full_name":"org/repo","html_url":"https://github.com/org/repo","owner":{"login":"org"},
          "created_at":"2021-03-01T00:00:00Z","license":{"spdx_id":"MIT"},"description":"A tool"},
          {"full_name":"evil/x","html_url":"https://evil.example/x"}]}""");
    var connector = new GitHubConnector(http, URI.create("https://api.github.com/search/repositories"));
    var items = connector.search(query("tool", "octocat", 2020, null));
    assertThat(http.last()).contains("q=tool user:octocat created:2020-01-01..*");
    assertThat(items).hasSize(1);
    assertThat(items.getFirst().snippet()).isEqualTo("Licence: MIT. A tool");
    connector.search(query("tool", "Jane Doe", null, null));
    assertThat(http.last()).contains("q=tool Jane Doe").doesNotContain("user:");
  }

  @Test
  void stackOverflowReadsCompressedAnswersAndConvertsYears() {
    var http = new FakeHttp("""
        {"items":[{"question_id":123,"title":"How to use &quot;attention&quot;?","link":"https://stackoverflow.com/q/123",
          "owner":{"display_name":"dev"},"creation_date":1609459200,"is_answered":true,"answer_count":2,"tags":["python","nlp"]}]}""");
    var items = new StackOverflowConnector(http, URI.create("https://api.stackexchange.com/2.3/search/advanced"))
        .search(query("attention", "", 2021, 2021));
    assertThat(http.last()).contains("fromdate=1609459200").contains("todate=1640995199");
    assertThat(items.getFirst().title()).isEqualTo("How to use \"attention\"?");
    assertThat(items.getFirst().year()).isEqualTo(2021);
    assertThat(items.getFirst().snippet()).isEqualTo("Answered · 2 answers · python, nlp");
    byte[] compressed = gzip("{\"a\":1}");
    assertThat(new String(CatalogHttp.gunzip(compressed))).isEqualTo("{\"a\":1}");
    assertThat(CatalogHttp.gunzip("plain".getBytes())).isEqualTo("plain".getBytes());
  }

  @Test
  void aWebpageListsMatchingHttpsLinksPdfsFirstAndNothingElse() {
    var http = new FakeHttp("""
        <html><head><title>Course &amp; papers</title></head><body>
        <a href="/notes/attention-transformer.html">Attention transformer notes</a>
        <a href="https://cdn.example/attention-transformer.pdf">Slides</a>
        <a href="http://insecure.example/attention-transformer">Insecure attention transformer</a>
        <a href="javascript:alert(1)">attention transformer</a>
        <a href="/other">Unrelated</a></body></html>""");
    var site = URI.create("https://course.example/index.html");
    var items = new WebpageConnector(http).search(new CatalogQuery("attention transformer", "", null, null, 4, 1, site));
    assertThat(http.asked).containsExactly(site);
    assertThat(items).extracting(CatalogEntry::url)
        .containsExactly("https://cdn.example/attention-transformer.pdf", "https://course.example/notes/attention-transformer.html");
    assertThat(items.getFirst().title()).isEqualTo("Slides [PDF]");
    assertThat(items.getFirst().snippet()).isEqualTo("Linked from Course & papers");
    // Without search words every https link of the page is listed.
    assertThat(new WebpageConnector(http).search(new CatalogQuery("", "", null, null, 10, 1, site))).hasSize(3);
    assertThat(new WebpageConnector(http).search(TOPIC)).isEmpty();
  }

  @Test
  void theRealHttpLayerDecompressesGzipAndTreatsOtherStatusesAsUnavailable() {
    var fetcher = org.mockito.Mockito.mock(com.begics.rag.preparation.scholarly.SafeHttpFetcher.class);
    var http = new CatalogHttp(fetcher, tools.jackson.databind.json.JsonMapper.builder().build());
    var status = new java.util.concurrent.atomic.AtomicInteger(200);
    org.mockito.Mockito.doAnswer(call -> {
      ((java.io.OutputStream) call.getArgument(4)).write(gzip("{\"items\":[1,2]}"));
      return new com.begics.rag.preparation.scholarly.SafeHttpFetcher.Fetched(status.get(), "application/json", call.getArgument(0));
    }).when(fetcher).get(org.mockito.ArgumentMatchers.any(URI.class), org.mockito.ArgumentMatchers.anyString(),
        org.mockito.ArgumentMatchers.anyMap(), org.mockito.ArgumentMatchers.anyLong(),
        org.mockito.ArgumentMatchers.any(java.io.OutputStream.class));
    assertThat(http.json(URI.create("https://api.example/x")).path("items").size()).isEqualTo(2);
    status.set(429);
    assertThatThrownBy(() -> http.json(URI.create("https://api.example/x")))
        .isInstanceOf(CatalogHttp.CatalogUnavailableException.class).hasMessage("answered with status 429");
  }

  @Test
  void aConnectorFailureIsAnUnavailableCatalog() {
    var http = new FakeHttp(uri -> null);
    assertThatThrownBy(() -> new CrossrefConnector(http, URI.create("https://api.crossref.org/works")).search(TOPIC))
        .isInstanceOf(CatalogHttp.CatalogUnavailableException.class).hasMessage("answered with status 404");
  }

  private static byte[] gzip(String text) {
    try {
      var out = new java.io.ByteArrayOutputStream();
      try (var zip = new java.util.zip.GZIPOutputStream(out)) {
        zip.write(text.getBytes());
      }
      return out.toByteArray();
    } catch (java.io.IOException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  @Test
  void connectorsNameTheirSource() {
    var http = new FakeHttp("{}");
    assertThat(List.of(new CrossrefConnector(http, URI.create("https://x.example")).source(),
        new DoajConnector(http, URI.create("https://x.example")).source(),
        new EuropePmcConnector(http, URI.create("https://x.example")).source(),
        new SemanticScholarConnector(http, URI.create("https://x.example")).source(),
        new HuggingFaceConnector(http, URI.create("https://x.example")).source(),
        new HalThesesConnector(http, URI.create("https://x.example")).source(),
        new GutenbergConnector(http, URI.create("https://x.example")).source(),
        new InternetArchiveConnector(http, URI.create("https://x.example")).source(),
        new OpenLibraryConnector(http, URI.create("https://x.example")).source(),
        new LibriVoxConnector(http, URI.create("https://x.example")).source(),
        new GitHubConnector(http, URI.create("https://x.example")).source(),
        new StackOverflowConnector(http, URI.create("https://x.example")).source(),
        new WebpageConnector(http).source(),
        new ArxivConnector(http, URI.create("https://x.example"), new RequestSpacing(Duration.ZERO, Duration.ZERO)).source()))
        .doesNotHaveDuplicates().hasSize(14);
  }
}

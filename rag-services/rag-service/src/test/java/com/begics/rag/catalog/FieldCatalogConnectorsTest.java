package com.begics.rag.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The catalogs for research data, code, law, medicine, finance and security, against their real response shapes. */
class FieldCatalogConnectorsTest {
  private static CatalogQuery query(String topic, String author, Integer from, Integer to, int page) {
    return new CatalogQuery(topic, author, from, to, 2, page, null);
  }

  @Test
  void zenodoSearchesAuthorAndYearsAndImportsByDoi() {
    var http = new FakeHttp("""
        {"hits":{"hits":[{"id":6786796,"doi":"10.5281/zenodo.6786796","links":{"self_html":"https://zenodo.org/records/6786796",
          "doi":"https://doi.org/10.5281/zenodo.6786796"},"metadata":{"title":"Abstract Machines Workshop",
          "publication_date":"2022-06-02","creators":[{"name":"Biernacka, Małgorzata"}],
          "description":"<p>Code for the paper</p>"}},
         {"id":1,"links":{"self_html":"http://insecure.example"},"metadata":{"title":"No safe link"}}]}}""");

    var records = new ZenodoConnector(http, URI.create("https://zenodo.org/api/records"))
        .search(query("abstract machines", "Biernacka", 2020, 2023, 2));

    assertThat(http.last()).contains("q=abstract machines creators.name:(Biernacka) "
        + "publication_date:[2020-01-01 TO 2023-12-31]").contains("size=2&page=2");
    assertThat(records).hasSize(1);
    var record = records.getFirst();
    assertThat(record.url()).isEqualTo("https://zenodo.org/records/6786796");
    assertThat(record.importKind()).isEqualTo(CatalogEntry.ImportKind.DOI);
    assertThat(record.importId()).isEqualTo("10.5281/zenodo.6786796");
    assertThat(record.authors()).containsExactly("Biernacka, Małgorzata");
    assertThat(record.year()).isEqualTo(2022);
    assertThat(record.snippet()).isEqualTo("Code for the paper");
  }

  @Test
  void mavenCentralLinksArtifactsAndSkipsOddCoordinates() {
    var http = new FakeHttp("""
        {"response":{"docs":[{"id":"org.springframework.ai:spring-ai-core","g":"org.springframework.ai",
          "a":"spring-ai-core","latestVersion":"1.1.0","p":"jar","timestamp":1797598177000},
          {"g":"bad/group","a":"x"}]}}""");

    var artifacts = new MavenCentralConnector(http, URI.create("https://central.sonatype.com/solrsearch/select"))
        .search(query("spring ai (core)", "", null, null, 3));

    assertThat(http.last()).contains("q=spring AND ai AND core&rows=2&start=4&wt=json");
    assertThat(new MavenCentralConnector(http, URI.create("https://x.example")).search(query("§§", "", null, null, 1)))
        .isEmpty();
    assertThat(artifacts).hasSize(1);
    assertThat(artifacts.getFirst().title()).isEqualTo("org.springframework.ai:spring-ai-core");
    assertThat(artifacts.getFirst().url())
        .isEqualTo("https://central.sonatype.com/artifact/org.springframework.ai/spring-ai-core");
    assertThat(artifacts.getFirst().snippet()).isEqualTo("Latest version 1.1.0 · jar");
    assertThat(artifacts.getFirst().year()).isEqualTo(2026);
  }

  @Test
  void hackerNewsFiltersYearsAndFallsBackToTheDiscussion() {
    var http = new FakeHttp("""
        {"hits":[{"title":"A loop transformer","url":"https://z.ai/blog/glm","author":"foo","created_at":"2026-11-23T10:06:43Z",
          "objectID":"50609685","points":1191},
         {"title":"Ask HN: anything?","url":null,"author":"bar","created_at":"2025-01-01T00:00:00Z","objectID":"42"},
         {"title":"Bad id","objectID":"x1"}]}""");

    var stories = new HackerNewsConnector(http, URI.create("https://hn.algolia.com/api/v1/search"))
        .search(query("transformer", "", 2025, 2026, 2));

    assertThat(http.last()).contains("query=transformer&tags=story&hitsPerPage=2&page=1")
        .contains("numericFilters=created_at_i>=1735689600,created_at_i<1798761600");
    assertThat(stories).hasSize(2);
    assertThat(stories.getFirst().url()).isEqualTo("https://z.ai/blog/glm");
    assertThat(stories.getFirst().snippet()).isEqualTo("1191 points · discussion: https://news.ycombinator.com/item?id=50609685");
    assertThat(stories.get(1).url()).isEqualTo("https://news.ycombinator.com/item?id=42");
    assertThat(stories.get(1).year()).isEqualTo(2025);
  }

  @Test
  void wikidataLinksItemsByIdWithoutAYear() {
    var http = new FakeHttp("""
        {"search":[{"id":"Q11658","label":"transformer","description":"electrical device"},{"id":"P31","label":"property"}]}""");

    var items = new WikidataConnector(http, URI.create("https://www.wikidata.org/w/api.php"))
        .search(query("transformer", "", null, null, 2));

    assertThat(http.last()).contains("action=wbsearchentities").contains("search=transformer&limit=2&continue=2");
    assertThat(items).hasSize(1);
    assertThat(items.getFirst().title()).isEqualTo("transformer (Q11658)");
    assertThat(items.getFirst().url()).isEqualTo("https://www.wikidata.org/wiki/Q11658");
    assertThat(items.getFirst().year()).isNull();
  }

  @Test
  void eurLexQueriesSparqlWithPlainWordsOnlyAndLinksTheAct() {
    var http = new FakeHttp("""
        {"results":{"bindings":[{"celex":{"value":"32016R0679"},"title":{"value":"General Data Protection Regulation"},
          "date":{"value":"2016-04-27"}},{"celex":{"value":"bad celex!"},"title":{"value":"x"}}]}}""");

    var acts = new EurLexConnector(http, URI.create("https://publications.europa.eu/webapi/rdf/sparql"))
        .search(query("data \"protection'} } DROP", "", 2010, 2020, 1));

    String sparql = http.last();
    assertThat(sparql).contains("bif:contains \"'data protection DROP'\"").contains("FILTER(YEAR(?date) >= 2010)")
        .contains("FILTER(YEAR(?date) <= 2020)").contains("LIMIT 2 OFFSET 0").doesNotContain("protection'}");
    assertThat(acts).hasSize(1);
    assertThat(acts.getFirst().url()).isEqualTo("https://eur-lex.europa.eu/legal-content/EN/TXT/?uri=CELEX:32016R0679");
    assertThat(acts.getFirst().year()).isEqualTo(2016);
    assertThat(acts.getFirst().snippet()).isEqualTo("CELEX 32016R0679 · 2016-04-27");
    assertThat(acts.getFirst().importKind()).isEqualTo(CatalogEntry.ImportKind.TEXT);
    assertThat(acts.getFirst().importId()).isEqualTo("32016R0679");
    assertThat(new EurLexConnector(http, URI.create("https://x.example")).search(query("\"'", "", null, null, 1))).isEmpty();
  }

  @Test
  void fedlexQueriesSparqlWithPlainWordsOnlyAndLinksTheSrAct() {
    var http = new FakeHttp("""
        {"results":{"bindings":[
          {"sr":{"value":"235.1"},"work":{"value":"https://fedlex.data.admin.ch/eli/cc/2022/491"},
           "title":{"value":"Bundesgesetz über den Datenschutz (DSG)"},"date":{"value":"2020-09-25"}},
          {"sr":{"value":"bad/sr!"},"work":{"value":"https://fedlex.data.admin.ch/eli/cc/2022/999"},
           "title":{"value":"Ignored"}},
          {"sr":{"value":"235.11"},"work":{"value":"https://evil.example/eli/cc/2022/568"},
           "title":{"value":"Verordnung über den Datenschutz (DSV)"},"date":{"value":"2022-08-31"}}]}}""");

    var acts = new FedlexConnector(http, URI.create("https://fedlex.data.admin.ch/sparqlendpoint"))
        .search(query("Datenschutz\" } DROP 235.1", "", 2020, 2023, 1));

    String sparql = http.last();
    assertThat(sparql).contains("CONTAINS(LCASE(STR(?title)), \"datenschutz drop 235.1\")")
        .contains("FILTER(YEAR(?date) >= 2020)").contains("FILTER(YEAR(?date) <= 2023)")
        .contains("LIMIT 2 OFFSET 0").doesNotContain("Datenschutz\" }")
        // Fedlex links an act to its expressions with isRealizedBy (there is no realizes triple) and lists repealed
        // acts too; only acts in force can be imported by SR number.
        .contains("?work jolux:isRealizedBy ?expr").doesNotContain("jolux:realizes ")
        .contains("?work jolux:inForceStatus <https://fedlex.data.admin.ch/vocabulary/enforcement-status/0>");
    assertThat(acts).hasSize(2);
    assertThat(acts.getFirst().id()).isEqualTo("235.1");
    assertThat(acts.getFirst().url()).isEqualTo("https://fedlex.data.admin.ch/eli/cc/2022/491");
    assertThat(acts.getFirst().year()).isEqualTo(2020);
    assertThat(acts.getFirst().snippet()).isEqualTo("SR 235.1 · 2020-09-25");
    assertThat(acts.getFirst().importKind()).isEqualTo(CatalogEntry.ImportKind.TEXT);
    assertThat(acts.getFirst().importId()).isEqualTo("235.1");
    assertThat(acts.get(1).url()).isEqualTo("https://www.fedlex.admin.ch/de/search?sr=235.11");
    assertThat(new FedlexConnector(http, URI.create("https://x.example")).search(query("\"'", "", null, null, 1))).isEmpty();
  }

  @Test
  void courtListenerSendsItsTokenAndNeedsOne() {
    var http = new FakeHttp("""
        {"results":[{"caseName":"Roe v. Example","court":"Supreme Court","dateFiled":"2020-03-01",
          "absolute_url":"/opinion/123/roe-v-example/","cluster_id":123,"opinions":[{"snippet":"We hold that"}]},
          {"caseName":"Bad link","absolute_url":"https://elsewhere.example/x"}]}""");

    var cases = new CourtListenerConnector(http, URI.create("https://www.courtlistener.com/api/rest/v4/search/"), " tok ")
        .search(query("privacy", "", 2019, 2021, 1));

    assertThat(http.last()).contains("type=o&q=privacy&page_size=2&page=1&filed_after=2019-01-01&filed_before=2021-12-31");
    assertThat(http.headers.getLast()).isEqualTo(Map.of("Authorization", "Token tok"));
    assertThat(cases).hasSize(1);
    assertThat(cases.getFirst().url()).isEqualTo("https://www.courtlistener.com/opinion/123/roe-v-example/");
    assertThat(cases.getFirst().authors()).containsExactly("Supreme Court");
    assertThat(cases.getFirst().importKind()).isEqualTo(CatalogEntry.ImportKind.NONE);
    assertThatThrownBy(() -> new CourtListenerConnector(http, URI.create("https://x.example"), " "))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void secEdgarLinksTheFiledDocument() {
    var http = new FakeHttp("""
        {"hits":{"hits":[{"_id":"0001161697-21-000289:ex_99-1.htm","_source":{"display_names":
          ["Artificial Intelligence Technology Solutions Inc.  (AITX)  (CIK 0001498148)"],"form":"10-K",
          "file_date":"2021-06-01","ciks":["0001498148"],"adsh":"0001161697-21-000289"}},
          {"_id":"broken","_source":{"adsh":"x"}}]}}""");

    var filings = new SecEdgarConnector(http, URI.create("https://efts.sec.gov/LATEST/search-index"))
        .search(query("artificial intelligence", "", 2021, null, 2));

    assertThat(http.last()).contains("q=artificial intelligence&forms=10-K,10-Q,8-K")
        .contains("dateRange=custom&startdt=2021-01-01&enddt=2999-12-31").contains("from=2");
    assertThat(filings).hasSize(1);
    assertThat(filings.getFirst().title())
        .isEqualTo("Artificial Intelligence Technology Solutions Inc. (AITX) — 10-K filed 2021-06-01");
    assertThat(filings.getFirst().url())
        .isEqualTo("https://www.sec.gov/Archives/edgar/data/1498148/000116169721000289/ex_99-1.htm");
  }

  @Test
  void clinicalTrialsLinksTheStudy() {
    var http = new FakeHttp("""
        {"studies":[{"protocolSection":{"identificationModule":{"nctId":"NCT01045447","briefTitle":"Insulin study"},
          "statusModule":{"overallStatus":"COMPLETED","startDateStruct":{"date":"2010-01"}},
          "sponsorCollaboratorsModule":{"leadSponsor":{"name":"Novo Nordisk A/S"}},
          "descriptionModule":{"briefSummary":"Conducted in Africa and Asia"}}},
         {"protocolSection":{"identificationModule":{"nctId":"NOT-AN-ID","briefTitle":"x"}}}]}""");

    var studies = new ClinicalTrialsConnector(http, URI.create("https://clinicaltrials.gov/api/v2/studies"))
        .search(query("insulin", "", null, null, 1));

    assertThat(http.last()).contains("query.term=insulin&pageSize=2");
    assertThat(studies).hasSize(1);
    assertThat(studies.getFirst().url()).isEqualTo("https://clinicaltrials.gov/study/NCT01045447");
    assertThat(studies.getFirst().snippet()).isEqualTo("completed · Conducted in Africa and Asia");
    assertThat(studies.getFirst().year()).isEqualTo(2010);
    assertThat(studies.getFirst().authors()).containsExactly("Novo Nordisk A/S");
    assertThat(studies.getFirst().importKind()).isEqualTo(CatalogEntry.ImportKind.TEXT);
    assertThat(studies.getFirst().importId()).isEqualTo("NCT01045447");
  }

  @Test
  void openFdaMatchesBrandOrGenericNamesWithSafeCharactersOnly() {
    var http = new FakeHttp("""
        {"results":[{"set_id":"00653b7c-7099-487e-9a01-e89781c21323","effective_time":"20260429",
          "openfda":{"brand_name":["Ibuprofen Dye Free"],"generic_name":["IBUPROFEN"],"manufacturer_name":["CVS Pharmacy"]},
          "indications_and_usage":["Uses temporarily relieves minor aches"]},{"set_id":"bad"}]}""");

    var labels = new OpenFdaConnector(http, URI.create("https://api.fda.gov/drug/label.json"))
        .search(query("ibuprofen\" OR x:(", "", null, null, 1));

    assertThat(http.last()).contains("search=openfda.brand_name:\"ibuprofen OR x\" openfda.generic_name:\"ibuprofen OR x\"")
        .contains("limit=2&skip=0");
    assertThat(labels).hasSize(1);
    assertThat(labels.getFirst().title()).isEqualTo("Ibuprofen Dye Free (IBUPROFEN)");
    assertThat(labels.getFirst().url())
        .isEqualTo("https://dailymed.nlm.nih.gov/dailymed/lookup.cfm?setid=00653b7c-7099-487e-9a01-e89781c21323");
    assertThat(labels.getFirst().year()).isEqualTo(2026);
    assertThat(labels.getFirst().importKind()).isEqualTo(CatalogEntry.ImportKind.TEXT);
    assertThat(labels.getFirst().importId()).isEqualTo("00653b7c-7099-487e-9a01-e89781c21323");
  }

  @Test
  void nvdSendsTheOptionalKeyAndUsesTheEnglishDescription() {
    var http = new FakeHttp("""
        {"vulnerabilities":[{"cve":{"id":"CVE-2021-44228","published":"2021-12-10T10:15:09.143",
          "descriptions":[{"lang":"es","value":"Spanish"},{"lang":"en","value":"Apache Log4j2 JNDI features"}]}},
          {"cve":{"id":"not-a-cve"}}]}""");

    var withKey = new NvdConnector(http, URI.create("https://services.nvd.nist.gov/rest/json/cves/2.0"), " key ");
    var found = withKey.search(query("log4j", "", null, null, 2));

    assertThat(http.last()).contains("keywordSearch=log4j&resultsPerPage=2&startIndex=2");
    assertThat(http.headers.getLast()).isEqualTo(Map.of("apiKey", "key"));
    assertThat(found).hasSize(1);
    assertThat(found.getFirst().snippet()).isEqualTo("Apache Log4j2 JNDI features");
    assertThat(found.getFirst().url()).isEqualTo("https://nvd.nist.gov/vuln/detail/CVE-2021-44228");

    new NvdConnector(http, URI.create("https://x.example"), "").search(query("log4j", "", null, null, 1));
    assertThat(http.headers.getLast()).isEmpty();
  }

  @Test
  void theFieldConnectorsNameDistinctSources() {
    var http = new FakeHttp("{}");
    var x = URI.create("https://x.example");
    assertThat(List.of(new ZenodoConnector(http, x).source(), new MavenCentralConnector(http, x).source(),
        new HackerNewsConnector(http, x).source(), new WikidataConnector(http, x).source(),
        new EurLexConnector(http, x).source(), new CourtListenerConnector(http, x, "t").source(),
        new SecEdgarConnector(http, x).source(), new ClinicalTrialsConnector(http, x).source(),
        new OpenFdaConnector(http, x).source(), new NvdConnector(http, x, null).source()))
        .doesNotHaveDuplicates().hasSize(10);
  }
}

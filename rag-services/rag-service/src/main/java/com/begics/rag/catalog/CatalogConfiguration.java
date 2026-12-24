package com.begics.rag.catalog;

import com.begics.rag.preparation.scholarly.SafeHttpFetcher;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

/**
 * Wires catalog search over the public catalogs (CourtListener only with an API token). Off unless {@code rag.catalog.enabled} is true, so a deployment
 * sends nothing to outside catalogs unless the operator opts in. All requests use the paper import's hardened fetcher.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "rag.catalog.enabled", havingValue = "true")
class CatalogConfiguration {
  @Bean
  CatalogSearchService catalogSearchService(
      SafeHttpFetcher scholarlyHttpFetcher, ObjectMapper objectMapper,
      @Value("${rag.catalog.budget:12s}") Duration budget,
      @Value("${rag.scholarly-import.arxiv-request-interval:3s}") Duration arxivInterval,
      @Value("${rag.catalog.nvd-api-key:}") String nvdApiKey,
      @Value("${rag.catalog.courtlistener-token:}") String courtListenerToken) {
    CatalogHttp http = new CatalogHttp(scholarlyHttpFetcher, objectMapper);
    List<CatalogConnector> connectors = new java.util.ArrayList<>(List.of(
        new ArxivConnector(http, URI.create("https://export.arxiv.org/api/query"),
            new RequestSpacing(arxivInterval, Duration.ofSeconds(6))),
        new OpenAlexConnector(http, URI.create("https://api.openalex.org/works"), false),
        new CrossrefConnector(http, URI.create("https://api.crossref.org/works")),
        new DoajConnector(http, URI.create("https://doaj.org/api/search/articles")),
        new EuropePmcConnector(http, URI.create("https://www.ebi.ac.uk/europepmc/webservices/rest/search")),
        new SemanticScholarConnector(http, URI.create("https://api.semanticscholar.org/graph/v1/paper/search")),
        new HuggingFaceConnector(http, URI.create("https://huggingface.co/api/papers/search")),
        new OpenAlexConnector(http, URI.create("https://api.openalex.org/works"), true),
        new HalThesesConnector(http, URI.create("https://api.archives-ouvertes.fr/search/")),
        new GutenbergConnector(http, URI.create("https://gutendex.com/books/")),
        new InternetArchiveConnector(http, URI.create("https://archive.org/advancedsearch.php")),
        new OpenLibraryConnector(http, URI.create("https://openlibrary.org/search.json")),
        new LibriVoxConnector(http, URI.create("https://librivox.org/api/feed/audiobooks")),
        new WikiConnector(http, URI.create("https://en.wikipedia.org"), CatalogSource.WIKIPEDIA),
        new WikiConnector(http, URI.create("https://en.wikisource.org"), CatalogSource.WIKISOURCE),
        new GitHubConnector(http, URI.create("https://api.github.com/search/repositories")),
        new StackOverflowConnector(http, URI.create("https://api.stackexchange.com/2.3/search/advanced")),
        new ZenodoConnector(http, URI.create("https://zenodo.org/api/records")),
        new OpenReviewConnector(http, URI.create("https://api2.openreview.net/notes/search")),
        new HuggingFaceDatasetsConnector(http, URI.create("https://huggingface.co/api/datasets")),
        new SwisscoveryConnector(http, URI.create("https://swisscovery.slsp.ch/view/sru/41SLSP_NETWORK")),
        new WikidataConnector(http, URI.create("https://www.wikidata.org/w/api.php")),
        new MavenCentralConnector(http, URI.create("https://central.sonatype.com/solrsearch/select")),
        new HackerNewsConnector(http, URI.create("https://hn.algolia.com/api/v1/search")),
        new EurLexConnector(http, URI.create("https://publications.europa.eu/webapi/rdf/sparql")),
        new FedlexConnector(http, URI.create("https://fedlex.data.admin.ch/sparqlendpoint")),
        new ClinicalTrialsConnector(http, URI.create("https://clinicaltrials.gov/api/v2/studies")),
        new OpenFdaConnector(http, URI.create("https://api.fda.gov/drug/label.json")),
        new SecEdgarConnector(http, URI.create("https://efts.sec.gov/LATEST/search-index")),
        new NvdConnector(http, URI.create("https://services.nvd.nist.gov/rest/json/cves/2.0"), nvdApiKey),
        new WebpageConnector(http)));
    // CourtListener answers only with an API token; without one it is not offered at all.
    if (courtListenerToken != null && !courtListenerToken.isBlank()) {
      connectors.add(new CourtListenerConnector(http,
          URI.create("https://www.courtlistener.com/api/rest/v4/search/"), courtListenerToken));
    }
    return new CatalogSearchService(connectors, budget);
  }
}

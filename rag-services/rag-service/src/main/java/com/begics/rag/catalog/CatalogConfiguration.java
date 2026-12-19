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
 * Wires catalog search over the 18 public catalogs. Off unless {@code rag.catalog.enabled} is true, so a deployment
 * sends nothing to outside catalogs unless the operator opts in. All requests use the paper import's hardened fetcher.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "rag.catalog.enabled", havingValue = "true")
class CatalogConfiguration {
  @Bean
  CatalogSearchService catalogSearchService(
      SafeHttpFetcher scholarlyHttpFetcher, ObjectMapper objectMapper,
      @Value("${rag.catalog.budget:12s}") Duration budget,
      @Value("${rag.scholarly-import.arxiv-request-interval:3s}") Duration arxivInterval) {
    CatalogHttp http = new CatalogHttp(scholarlyHttpFetcher, objectMapper);
    List<CatalogConnector> connectors = List.of(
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
        new WebpageConnector(http));
    return new CatalogSearchService(connectors, budget);
  }
}

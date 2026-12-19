package com.begics.rag.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** Semantic Scholar papers; an arXiv id imports by arXiv id, otherwise a DOI by DOI. Busy without an API key. */
final class SemanticScholarConnector implements CatalogConnector {
  private final CatalogHttp http;
  private final URI base;

  SemanticScholarConnector(CatalogHttp http, URI base) {
    this.http = http;
    this.base = base;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.SEMANTIC_SCHOLAR;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    String years = query.yearFrom() == null && query.yearTo() == null ? ""
        : "&year=" + (query.yearFrom() == null ? "" : query.yearFrom()) + "-" + (query.yearTo() == null ? "" : query.yearTo());
    URI uri = URI.create(base + "?query=" + CatalogHttp.encode(query.combined()) + "&limit=" + query.limit()
        + "&offset=" + query.offset() + "&fields=title,authors,year,externalIds,url,abstract" + years);
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode paper : http.json(uri).path("data")) {
      String title = Connectors.text(paper.path("title"));
      String url = Connectors.https(Connectors.text(paper.path("url")));
      if (title.isBlank() || url == null) continue;
      String arxiv = Connectors.text(paper.path("externalIds").path("ArXiv"));
      String doi = Connectors.doi(Connectors.text(paper.path("externalIds").path("DOI")));
      boolean byArxiv = arxiv.matches("[0-9]{4}\\.[0-9]{4,5}|[a-z-]+(\\.[A-Z]{2})?/[0-9]{7}");
      entries.add(CatalogEntry.of(CatalogSource.SEMANTIC_SCHOLAR, Connectors.text(paper.path("paperId")), title,
          Connectors.names(paper.path("authors"), "name"), Connectors.year(paper.path("year")),
          Connectors.text(paper.path("abstract")), url,
          byArxiv ? CatalogEntry.ImportKind.ARXIV : CatalogEntry.ImportKind.DOI, byArxiv ? arxiv : doi));
    }
    return entries;
  }
}

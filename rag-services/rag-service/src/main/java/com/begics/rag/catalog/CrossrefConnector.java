package com.begics.rag.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** Crossref works; every result has a DOI, and the import checks whether an open copy exists. */
final class CrossrefConnector implements CatalogConnector {
  private final CatalogHttp http;
  private final URI base;

  CrossrefConnector(CatalogHttp http, URI base) {
    this.http = http;
    this.base = base;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.CROSSREF;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    StringBuilder url = new StringBuilder(base + "?rows=" + query.limit() + "&offset=" + query.offset()
        + "&select=DOI,title,author,issued,URL,abstract");
    if (!query.topic().isEmpty()) url.append("&query.bibliographic=").append(CatalogHttp.encode(query.topic()));
    if (!query.author().isEmpty()) url.append("&query.author=").append(CatalogHttp.encode(query.author()));
    List<String> filters = new ArrayList<>();
    if (query.yearFrom() != null) filters.add("from-pub-date:" + query.yearFrom());
    if (query.yearTo() != null) filters.add("until-pub-date:" + query.yearTo());
    if (!filters.isEmpty()) url.append("&filter=").append(CatalogHttp.encode(String.join(",", filters)));
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode item : http.json(URI.create(url.toString())).path("message").path("items")) {
      String doi = Connectors.doi(Connectors.text(item.path("DOI")));
      String title = Connectors.text(item.path("title"));
      if (doi == null || title.isBlank()) continue;
      List<String> authors = new ArrayList<>();
      for (JsonNode author : item.path("author")) {
        String name = (Connectors.text(author.path("given")) + " " + Connectors.text(author.path("family"))).strip();
        if (name.isEmpty()) name = Connectors.text(author.path("name"));
        if (!name.isBlank()) authors.add(name);
      }
      Integer year = Connectors.year(item.path("issued").path("date-parts").path(0).path(0));
      entries.add(CatalogEntry.of(CatalogSource.CROSSREF, doi, title, authors, year,
          Connectors.text(item.path("abstract")), "https://doi.org/" + doi, CatalogEntry.ImportKind.DOI, doi));
    }
    return entries;
  }
}

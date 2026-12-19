package com.begics.rag.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** Europe PMC biomedical literature; results with a DOI import by DOI. Only the first page is offered. */
final class EuropePmcConnector implements CatalogConnector {
  private final CatalogHttp http;
  private final URI base;

  EuropePmcConnector(CatalogHttp http, URI base) {
    this.http = http;
    this.base = base;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.EUROPE_PMC;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    if (query.page() > 1) return List.of();
    List<String> parts = new ArrayList<>();
    if (!query.topic().isEmpty()) parts.add("(" + query.topic().replace("\"", " ") + ")");
    if (!query.author().isEmpty()) parts.add("AUTH:\"" + query.author().replace("\"", " ") + "\"");
    if (query.yearFrom() != null || query.yearTo() != null) {
      parts.add("PUB_YEAR:[" + (query.yearFrom() == null ? 1800 : query.yearFrom()) + " TO "
          + (query.yearTo() == null ? 2999 : query.yearTo()) + "]");
    }
    URI uri = URI.create(base + "?query=" + CatalogHttp.encode(String.join(" AND ", parts))
        + "&format=json&pageSize=" + query.limit());
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode result : http.json(uri).path("resultList").path("result")) {
      String id = Connectors.text(result.path("id"));
      String source = Connectors.text(result.path("source"));
      String title = Connectors.text(result.path("title"));
      if (title.isBlank() || !id.matches("[A-Za-z0-9]+") || !source.matches("[A-Z]+")) continue;
      String doi = Connectors.doi(Connectors.text(result.path("doi")));
      String authors = Connectors.text(result.path("authorString")).replaceAll("\\.$", "");
      entries.add(CatalogEntry.of(CatalogSource.EUROPE_PMC, source + ":" + id, title,
          authors.isBlank() ? List.of() : List.of(authors.split(",\\s*")), Connectors.year(result.path("pubYear")),
          "", "https://europepmc.org/article/" + source + "/" + id, CatalogEntry.ImportKind.DOI, doi));
    }
    return entries;
  }
}

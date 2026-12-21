package com.begics.rag.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/** US case law (opinions) from CourtListener. Needs an API token; without one the connector is not offered. */
final class CourtListenerConnector implements CatalogConnector {
  private final CatalogHttp http;
  private final URI base;
  private final String token;

  CourtListenerConnector(CatalogHttp http, URI base, String token) {
    if (token == null || token.isBlank()) throw new IllegalArgumentException("CourtListener needs an API token");
    this.http = http;
    this.base = base;
    this.token = token.strip();
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.COURTLISTENER;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    StringBuilder uri = new StringBuilder(base + "?type=o&q=" + CatalogHttp.encode(query.combined())
        + "&page_size=" + query.limit() + "&page=" + query.page());
    if (query.yearFrom() != null) uri.append("&filed_after=").append(query.yearFrom()).append("-01-01");
    if (query.yearTo() != null) uri.append("&filed_before=").append(query.yearTo()).append("-12-31");
    List<CatalogEntry> entries = new ArrayList<>();
    JsonNode results = http.json(URI.create(uri.toString()), Map.of("Authorization", "Token " + token)).path("results");
    for (JsonNode result : results) {
      String name = Connectors.text(result.path("caseName"));
      String path = Connectors.text(result.path("absolute_url"));
      if (name.isBlank() || !path.matches("/[A-Za-z0-9/_-]{1,300}")) continue;
      String court = Connectors.text(result.path("court"));
      String snippet = Connectors.text(result.path("opinions").path(0).path("snippet"));
      entries.add(CatalogEntry.of(source(), Connectors.text(result.path("cluster_id")), name,
          court.isBlank() ? List.of() : List.of(court), Connectors.year(result.path("dateFiled")), snippet,
          "https://www.courtlistener.com" + path, CatalogEntry.ImportKind.NONE, null));
    }
    return entries;
  }
}

package com.begics.rag.catalog;

import java.net.URI;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** Hacker News stories through the Algolia search API. Links to the story, or to its discussion. */
final class HackerNewsConnector implements CatalogConnector {
  private final CatalogHttp http;
  private final URI base;

  HackerNewsConnector(CatalogHttp http, URI base) {
    this.http = http;
    this.base = base;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.HACKER_NEWS;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    List<String> numeric = new ArrayList<>();
    if (query.yearFrom() != null) {
      numeric.add("created_at_i>=" + LocalDate.of(query.yearFrom(), 1, 1).atStartOfDay().toEpochSecond(ZoneOffset.UTC));
    }
    if (query.yearTo() != null) {
      numeric.add("created_at_i<" + LocalDate.of(query.yearTo() + 1, 1, 1).atStartOfDay().toEpochSecond(ZoneOffset.UTC));
    }
    URI uri = URI.create(base + "?query=" + CatalogHttp.encode(query.combined()) + "&tags=story&hitsPerPage="
        + query.limit() + "&page=" + (query.page() - 1)
        + (numeric.isEmpty() ? "" : "&numericFilters=" + CatalogHttp.encode(String.join(",", numeric))));
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode hit : http.json(uri).path("hits")) {
      String id = Connectors.text(hit.path("objectID"));
      String title = Connectors.text(hit.path("title"));
      if (title.isBlank() || !id.matches("\\d{1,12}")) continue;
      String discussion = "https://news.ycombinator.com/item?id=" + id;
      String url = Connectors.firstHttps(Connectors.text(hit.path("url")), discussion);
      String author = Connectors.text(hit.path("author"));
      String points = hit.path("points").isNumber() ? hit.path("points").intValue() + " points · " : "";
      entries.add(CatalogEntry.of(source(), id, title, author.isBlank() ? List.of() : List.of(author),
          Connectors.year(hit.path("created_at")), points + "discussion: " + discussion, url,
          CatalogEntry.ImportKind.NONE, null));
    }
    return entries;
  }
}

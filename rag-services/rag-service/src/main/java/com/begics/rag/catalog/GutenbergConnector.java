package com.begics.rag.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** Project Gutenberg books through Gutendex; only books without copyright restrictions are listed. Link only. */
final class GutenbergConnector implements CatalogConnector {
  private final CatalogHttp http;
  private final URI base;

  GutenbergConnector(CatalogHttp http, URI base) {
    this.http = http;
    this.base = base;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.GUTENBERG;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    URI uri = URI.create(base + "?copyright=false&search=" + CatalogHttp.encode(query.combined()) + "&page=" + query.page());
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode book : http.json(uri).path("results")) {
      if (book.path("copyright").asBoolean(true)) continue;
      String id = Connectors.text(book.path("id"));
      String title = Connectors.text(book.path("title"));
      if (title.isBlank() || !id.matches("\\d+")) continue;
      Integer year = null;
      for (JsonNode author : book.path("authors")) {
        if (author.path("death_year").isNumber()) year = author.path("death_year").intValue();
      }
      entries.add(CatalogEntry.of(CatalogSource.GUTENBERG, id, title, Connectors.names(book.path("authors"), "name"),
          null, "Public domain in the USA" + (year == null ? "" : "; author died " + year) + ".",
          "https://www.gutenberg.org/ebooks/" + id, CatalogEntry.ImportKind.NONE, null));
      if (entries.size() == query.limit()) break;
    }
    return entries;
  }
}

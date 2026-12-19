package com.begics.rag.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** Open Library catalogue records (metadata; lending is on Open Library). Link only. */
final class OpenLibraryConnector implements CatalogConnector {
  private final CatalogHttp http;
  private final URI base;

  OpenLibraryConnector(CatalogHttp http, URI base) {
    this.http = http;
    this.base = base;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.OPEN_LIBRARY;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    StringBuilder url = new StringBuilder(base + "?limit=" + query.limit() + "&page=" + query.page()
        + "&fields=key,title,author_name,first_publish_year,ebook_access");
    if (!query.topic().isEmpty()) url.append("&q=").append(CatalogHttp.encode(query.topic()));
    if (!query.author().isEmpty()) url.append("&author=").append(CatalogHttp.encode(query.author()));
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode doc : http.json(URI.create(url.toString())).path("docs")) {
      String key = Connectors.text(doc.path("key"));
      String title = Connectors.text(doc.path("title"));
      if (title.isBlank() || !key.matches("/works/OL\\d+W")) continue;
      String access = Connectors.text(doc.path("ebook_access"));
      entries.add(CatalogEntry.of(CatalogSource.OPEN_LIBRARY, key, title, Connectors.names(doc.path("author_name"), null),
          Connectors.year(doc.path("first_publish_year")), access.isBlank() ? "" : "E-book access: " + access + ".",
          "https://openlibrary.org" + key, CatalogEntry.ImportKind.NONE, null));
    }
    return entries;
  }
}

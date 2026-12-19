package com.begics.rag.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** LibriVox public-domain audiobooks, searched by title. Link only. */
final class LibriVoxConnector implements CatalogConnector {
  private final CatalogHttp http;
  private final URI base;

  LibriVoxConnector(CatalogHttp http, URI base) {
    this.http = http;
    this.base = base;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.LIBRIVOX;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    if (query.topic().isEmpty()) return List.of();
    URI uri = URI.create(base + "?title=" + CatalogHttp.encode("^" + query.topic()) + "&format=json&limit=" + query.limit());
    JsonNode root;
    try {
      root = http.json(uri);
    } catch (CatalogHttp.CatalogUnavailableException notFound) {
      // LibriVox answers 404 when nothing matches.
      if (notFound.getMessage().endsWith("404")) return List.of();
      throw notFound;
    }
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode book : root.path("books")) {
      String title = Connectors.text(book.path("title"));
      String url = Connectors.https(Connectors.text(book.path("url_librivox")));
      if (title.isBlank() || url == null) continue;
      List<String> authors = new ArrayList<>();
      for (JsonNode author : book.path("authors")) {
        String name = (Connectors.text(author.path("first_name")) + " " + Connectors.text(author.path("last_name"))).strip();
        if (!name.isEmpty()) authors.add(name);
      }
      String time = Connectors.text(book.path("totaltime"));
      entries.add(CatalogEntry.of(CatalogSource.LIBRIVOX, Connectors.text(book.path("id")), title, authors,
          Connectors.year(book.path("copyright_year")), time.isBlank() ? "Audiobook." : "Audiobook, " + time + ".",
          url, CatalogEntry.ImportKind.NONE, null));
    }
    return entries;
  }
}

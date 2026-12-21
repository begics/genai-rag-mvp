package com.begics.rag.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** Internet Archive texts; the licence, when the item states one, is shown. Link only. */
final class InternetArchiveConnector implements CatalogConnector {
  private final CatalogHttp http;
  private final URI base;

  InternetArchiveConnector(CatalogHttp http, URI base) {
    this.http = http;
    this.base = base;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.INTERNET_ARCHIVE;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    List<String> parts = new ArrayList<>();
    if (!query.topic().isEmpty()) parts.add("(" + query.topic().replace("\"", " ") + ")");
    if (!query.author().isEmpty()) parts.add("creator:(" + query.author().replace("\"", " ") + ")");
    parts.add("mediatype:texts");
    if (query.yearFrom() != null || query.yearTo() != null) {
      parts.add("year:[" + (query.yearFrom() == null ? 1000 : query.yearFrom()) + " TO "
          + (query.yearTo() == null ? 2999 : query.yearTo()) + "]");
    }
    URI uri = URI.create(base + "?q=" + CatalogHttp.encode(String.join(" AND ", parts))
        + "&fl%5B%5D=identifier&fl%5B%5D=title&fl%5B%5D=creator&fl%5B%5D=year&fl%5B%5D=description&fl%5B%5D=licenseurl"
        + "&rows=" + query.limit() + "&page=" + query.page() + "&output=json");
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode doc : http.json(uri).path("response").path("docs")) {
      String id = Connectors.text(doc.path("identifier"));
      String title = Connectors.text(doc.path("title"));
      if (title.isBlank() || !id.matches("[A-Za-z0-9._-]+")) continue;
      List<String> creators = doc.path("creator").isArray()
          ? Connectors.names(doc.path("creator"), null) : List.of(Connectors.text(doc.path("creator")));
      String licence = Connectors.text(doc.path("licenseurl"));
      String snippet = (licence.isBlank() ? "No licence stated. " : "Licence: " + licence + ". ")
          + Connectors.text(doc.path("description"));
      // Openly licensed texts can be imported; the import checks the licence and the scan quality again.
      boolean open = licence.matches("https?://creativecommons\\.org/(licenses|publicdomain)/.*");
      entries.add(CatalogEntry.of(CatalogSource.INTERNET_ARCHIVE, id, title, creators, Connectors.year(doc.path("year")),
          snippet, "https://archive.org/details/" + id,
          open ? CatalogEntry.ImportKind.TEXT : CatalogEntry.ImportKind.NONE, open ? id : null));
    }
    return entries;
  }
}

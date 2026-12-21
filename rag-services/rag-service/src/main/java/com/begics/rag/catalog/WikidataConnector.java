package com.begics.rag.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** Wikidata items by label. Link only, no year. */
final class WikidataConnector implements CatalogConnector {
  private final CatalogHttp http;
  private final URI base;

  WikidataConnector(CatalogHttp http, URI base) {
    this.http = http;
    this.base = base;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.WIKIDATA;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    URI uri = URI.create(base + "?action=wbsearchentities&format=json&language=en&uselang=en&type=item&search="
        + CatalogHttp.encode(query.combined()) + "&limit=" + query.limit() + "&continue=" + query.offset());
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode item : http.json(uri).path("search")) {
      String id = Connectors.text(item.path("id"));
      String label = Connectors.text(item.path("label"));
      if (!id.matches("Q\\d{1,12}") || label.isBlank()) continue;
      entries.add(CatalogEntry.of(source(), id, label + " (" + id + ")", List.of(), null,
          Connectors.text(item.path("description")), "https://www.wikidata.org/wiki/" + id,
          CatalogEntry.ImportKind.NONE, null));
    }
    return entries;
  }
}

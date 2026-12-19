package com.begics.rag.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** Wikipedia or Wikisource pages through the MediaWiki search API. Link only. */
final class WikiConnector implements CatalogConnector {
  private final CatalogHttp http;
  private final URI site;
  private final CatalogSource source;

  /** @param site the wiki's address, for example {@code https://en.wikipedia.org} */
  WikiConnector(CatalogHttp http, URI site, CatalogSource source) {
    this.http = http;
    this.site = site;
    this.source = source;
  }

  @Override
  public CatalogSource source() {
    return source;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    URI uri = URI.create(site + "/w/api.php?action=query&list=search&format=json&srsearch="
        + CatalogHttp.encode(query.combined()) + "&srlimit=" + query.limit() + "&sroffset=" + query.offset());
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode page : http.json(uri).path("query").path("search")) {
      String title = Connectors.text(page.path("title"));
      if (title.isBlank()) continue;
      String path = CatalogHttp.encode(title.replace(' ', '_')).replace("+", "%20").replace("%2F", "/");
      entries.add(CatalogEntry.of(source, title, title, List.of(), null, Connectors.text(page.path("snippet")),
          site + "/wiki/" + path, CatalogEntry.ImportKind.NONE, null));
    }
    return entries;
  }
}

package com.begics.rag.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** Zenodo records (papers, datasets, software). Records with a DOI import by DOI when it is open access. */
final class ZenodoConnector implements CatalogConnector {
  private final CatalogHttp http;
  private final URI base;

  ZenodoConnector(CatalogHttp http, URI base) {
    this.http = http;
    this.base = base;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.ZENODO;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    String search = query.topic();
    if (!query.author().isEmpty()) search += " creators.name:(" + query.author() + ")";
    if (query.yearFrom() != null || query.yearTo() != null) {
      search += " publication_date:[" + (query.yearFrom() == null ? "*" : query.yearFrom() + "-01-01") + " TO "
          + (query.yearTo() == null ? "*" : query.yearTo() + "-12-31") + "]";
    }
    URI uri = URI.create(base + "?q=" + CatalogHttp.encode(search.strip()) + "&size=" + query.limit()
        + "&page=" + query.page());
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode record : http.json(uri).path("hits").path("hits")) {
      JsonNode metadata = record.path("metadata");
      String title = Connectors.text(metadata.path("title"));
      String url = Connectors.firstHttps(Connectors.text(record.path("links").path("self_html")),
          Connectors.text(record.path("links").path("doi")));
      if (title.isBlank() || url == null) continue;
      String doi = Connectors.doi(Connectors.text(record.path("doi")));
      entries.add(CatalogEntry.of(source(), Connectors.text(record.path("id")), title,
          Connectors.names(metadata.path("creators"), "name"), Connectors.year(metadata.path("publication_date")),
          Connectors.text(metadata.path("description")), url, CatalogEntry.ImportKind.DOI, doi));
    }
    return entries;
  }
}

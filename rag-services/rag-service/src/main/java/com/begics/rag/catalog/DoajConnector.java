package com.begics.rag.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** DOAJ articles from open-access journals; results with a DOI import by DOI. */
final class DoajConnector implements CatalogConnector {
  private final CatalogHttp http;
  private final URI base;

  DoajConnector(CatalogHttp http, URI base) {
    this.http = http;
    this.base = base;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.DOAJ;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    String search = query.topic().isEmpty() ? "" : query.topic();
    if (!query.author().isEmpty()) search = (search + " bibjson.author.name:\"" + query.author().replace("\"", " ") + "\"").strip();
    URI uri = URI.create(base + "/" + CatalogHttp.encode(search).replace("+", "%20")
        + "?page=" + query.page() + "&pageSize=" + query.limit());
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode result : http.json(uri).path("results")) {
      JsonNode bib = result.path("bibjson");
      String doi = null;
      for (JsonNode identifier : bib.path("identifier")) {
        if ("doi".equalsIgnoreCase(Connectors.text(identifier.path("type")))) doi = Connectors.doi(Connectors.text(identifier.path("id")));
      }
      String fullText = null;
      for (JsonNode link : bib.path("link")) {
        if ("fulltext".equalsIgnoreCase(Connectors.text(link.path("type")))) fullText = Connectors.text(link.path("url"));
      }
      String url = Connectors.firstHttps(fullText, doi == null ? null : "https://doi.org/" + doi,
          "https://doaj.org/article/" + Connectors.text(result.path("id")));
      String title = Connectors.text(bib.path("title"));
      if (title.isBlank()) continue;
      entries.add(CatalogEntry.of(CatalogSource.DOAJ, Connectors.text(result.path("id")), title,
          Connectors.names(bib.path("author"), "name"), Connectors.year(bib.path("year")),
          Connectors.text(bib.path("abstract")), url, CatalogEntry.ImportKind.DOI, doi));
    }
    return entries;
  }
}

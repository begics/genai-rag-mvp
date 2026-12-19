package com.begics.rag.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** HAL theses (the French open archive); a DOI imports by DOI, otherwise the thesis opens on HAL. */
final class HalThesesConnector implements CatalogConnector {
  private final CatalogHttp http;
  private final URI base;

  HalThesesConnector(CatalogHttp http, URI base) {
    this.http = http;
    this.base = base;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.HAL_THESES;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    StringBuilder url = new StringBuilder(base + "?q=" + CatalogHttp.encode(query.topic().isEmpty() ? "*" : query.topic())
        + "&fq=" + CatalogHttp.encode("docType_s:THESE"));
    if (!query.author().isEmpty()) {
      url.append("&fq=").append(CatalogHttp.encode("authFullName_t:\"" + query.author().replace("\"", " ") + "\""));
    }
    if (query.yearFrom() != null || query.yearTo() != null) {
      url.append("&fq=").append(CatalogHttp.encode("producedDateY_i:[" + (query.yearFrom() == null ? "*" : query.yearFrom())
          + " TO " + (query.yearTo() == null ? "*" : query.yearTo()) + "]"));
    }
    url.append("&fl=title_s,authFullName_s,producedDateY_i,uri_s,halId_s,doiId_s,abstract_s&rows=").append(query.limit())
        .append("&start=").append(query.offset()).append("&wt=json");
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode doc : http.json(URI.create(url.toString())).path("response").path("docs")) {
      String title = Connectors.text(doc.path("title_s"));
      String link = Connectors.https(Connectors.text(doc.path("uri_s")));
      if (title.isBlank() || link == null) continue;
      entries.add(CatalogEntry.of(CatalogSource.HAL_THESES, Connectors.text(doc.path("halId_s")), title,
          Connectors.names(doc.path("authFullName_s"), null), Connectors.year(doc.path("producedDateY_i")),
          Connectors.text(doc.path("abstract_s")), link, CatalogEntry.ImportKind.DOI,
          Connectors.doi(Connectors.text(doc.path("doiId_s")))));
    }
    return entries;
  }
}

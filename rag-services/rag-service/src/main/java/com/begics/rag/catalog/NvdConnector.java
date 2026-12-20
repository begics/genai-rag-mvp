package com.begics.rag.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/** Vulnerabilities (CVE) from the NIST National Vulnerability Database. An optional API key raises the rate limit. */
final class NvdConnector implements CatalogConnector {
  private final CatalogHttp http;
  private final URI base;
  private final Map<String, String> headers;

  NvdConnector(CatalogHttp http, URI base, String apiKey) {
    this.http = http;
    this.base = base;
    this.headers = apiKey == null || apiKey.isBlank() ? Map.of() : Map.of("apiKey", apiKey.strip());
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.NVD;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    URI uri = URI.create(base + "?keywordSearch=" + CatalogHttp.encode(query.combined()) + "&resultsPerPage="
        + query.limit() + "&startIndex=" + query.offset());
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode vulnerability : http.json(uri, headers).path("vulnerabilities")) {
      JsonNode cve = vulnerability.path("cve");
      String id = Connectors.text(cve.path("id"));
      if (!id.matches("CVE-\\d{4}-\\d{4,8}")) continue;
      String description = "";
      for (JsonNode text : cve.path("descriptions")) {
        if ("en".equals(Connectors.text(text.path("lang")))) {
          description = Connectors.text(text.path("value"));
          break;
        }
      }
      entries.add(CatalogEntry.of(source(), id, id, List.of(), Connectors.year(cve.path("published")), description,
          "https://nvd.nist.gov/vuln/detail/" + id, CatalogEntry.ImportKind.NONE, null));
    }
    return entries;
  }
}

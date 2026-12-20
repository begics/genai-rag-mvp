package com.begics.rag.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/**
 * US drug labels from openFDA, matched on brand or generic name. The name is reduced to letters, digits, spaces and
 * hyphens, so it cannot change the openFDA query. Links to the label on DailyMed.
 */
final class OpenFdaConnector implements CatalogConnector {
  private final CatalogHttp http;
  private final URI base;

  OpenFdaConnector(CatalogHttp http, URI base) {
    this.http = http;
    this.base = base;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.OPENFDA;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    String name = query.combined().replaceAll("[^\\p{L}\\p{N} -]", " ").strip().replaceAll("\\s+", " ");
    if (name.isEmpty()) return List.of();
    String phrase = "\"" + name + "\"";
    URI uri = URI.create(base + "?search=" + CatalogHttp.encode("openfda.brand_name:" + phrase)
        + "+" + CatalogHttp.encode("openfda.generic_name:" + phrase) + "&limit=" + query.limit()
        + "&skip=" + query.offset());
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode label : http.json(uri).path("results")) {
      String setId = Connectors.text(label.path("set_id"));
      if (!setId.matches("[0-9a-fA-F-]{36}")) continue;
      JsonNode names = label.path("openfda");
      String brand = Connectors.text(names.path("brand_name"));
      String generic = Connectors.text(names.path("generic_name"));
      String title = brand.isBlank() ? generic : generic.isBlank() || generic.equalsIgnoreCase(brand)
          ? brand : brand + " (" + generic + ")";
      if (title.isBlank()) continue;
      entries.add(CatalogEntry.of(source(), setId, title, Connectors.names(names.path("manufacturer_name"), null),
          Connectors.year(label.path("effective_time")), Connectors.text(label.path("indications_and_usage")),
          "https://dailymed.nlm.nih.gov/dailymed/lookup.cfm?setid=" + setId, CatalogEntry.ImportKind.TEXT, setId));
    }
    return entries;
  }
}

package com.begics.rag.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** Registered clinical studies from ClinicalTrials.gov. The API pages by token, so only the first page is offered. */
final class ClinicalTrialsConnector implements CatalogConnector {
  private final CatalogHttp http;
  private final URI base;

  ClinicalTrialsConnector(CatalogHttp http, URI base) {
    this.http = http;
    this.base = base;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.CLINICAL_TRIALS;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    URI uri = URI.create(base + "?query.term=" + CatalogHttp.encode(query.combined()) + "&pageSize=" + query.limit()
        + "&format=json");
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode study : http.json(uri).path("studies")) {
      JsonNode protocol = study.path("protocolSection");
      String id = Connectors.text(protocol.path("identificationModule").path("nctId"));
      String title = Connectors.text(protocol.path("identificationModule").path("briefTitle"));
      if (!id.matches("NCT\\d{8}") || title.isBlank()) continue;
      String sponsor = Connectors.text(protocol.path("sponsorCollaboratorsModule").path("leadSponsor").path("name"));
      String status = Connectors.text(protocol.path("statusModule").path("overallStatus"));
      String summary = Connectors.text(protocol.path("descriptionModule").path("briefSummary"));
      entries.add(CatalogEntry.of(source(), id, title, sponsor.isBlank() ? List.of() : List.of(sponsor),
          Connectors.year(protocol.path("statusModule").path("startDateStruct").path("date")),
          (status.isBlank() ? "" : status.replace('_', ' ').toLowerCase(java.util.Locale.ROOT) + " · ") + summary,
          "https://clinicaltrials.gov/study/" + id, CatalogEntry.ImportKind.NONE, null));
    }
    return entries;
  }
}

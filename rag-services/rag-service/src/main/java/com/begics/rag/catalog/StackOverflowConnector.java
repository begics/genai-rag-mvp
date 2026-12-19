package com.begics.rag.catalog;

import java.net.URI;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** Stack Overflow questions (content under CC BY-SA). Link only. */
final class StackOverflowConnector implements CatalogConnector {
  private final CatalogHttp http;
  private final URI base;

  StackOverflowConnector(CatalogHttp http, URI base) {
    this.http = http;
    this.base = base;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.STACK_OVERFLOW;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    StringBuilder url = new StringBuilder(base + "?site=stackoverflow&order=desc&sort=relevance&pagesize="
        + query.limit() + "&page=" + query.page() + "&q=" + CatalogHttp.encode(query.combined()));
    if (query.yearFrom() != null) {
      url.append("&fromdate=").append(LocalDate.of(query.yearFrom(), 1, 1).atStartOfDay().toEpochSecond(ZoneOffset.UTC));
    }
    if (query.yearTo() != null) {
      url.append("&todate=").append(LocalDate.of(query.yearTo(), 12, 31).atTime(23, 59, 59).toEpochSecond(ZoneOffset.UTC));
    }
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode item : http.json(URI.create(url.toString())).path("items")) {
      String id = Connectors.text(item.path("question_id"));
      String title = Connectors.text(item.path("title"));
      if (title.isBlank() || !id.matches("\\d+")) continue;
      Integer year = item.path("creation_date").isNumber()
          ? java.time.Instant.ofEpochSecond(item.path("creation_date").longValue()).atZone(ZoneOffset.UTC).getYear() : null;
      String answers = item.path("is_answered").asBoolean(false) ? "Answered" : "Not answered";
      entries.add(CatalogEntry.of(CatalogSource.STACK_OVERFLOW, id, title,
          List.of(Connectors.text(item.path("owner").path("display_name"))), year,
          answers + " · " + item.path("answer_count").asInt(0) + " answers · " + String.join(", ", Connectors.names(item.path("tags"), null)),
          "https://stackoverflow.com/questions/" + id, CatalogEntry.ImportKind.NONE, null));
    }
    return entries;
  }
}

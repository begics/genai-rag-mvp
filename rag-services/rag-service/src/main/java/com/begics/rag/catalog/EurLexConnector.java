package com.begics.rag.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * EU legal acts from the Publications Office's SPARQL endpoint (EUR-Lex), matched on the English title. The search
 * words are reduced to letters, digits and spaces, so they cannot change the query.
 */
final class EurLexConnector implements CatalogConnector {
  private static final String ENGLISH = "<http://publications.europa.eu/resource/authority/language/ENG>";
  private final CatalogHttp http;
  private final URI base;

  EurLexConnector(CatalogHttp http, URI base) {
    this.http = http;
    this.base = base;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.EUR_LEX;
  }

  static String words(String text) {
    return text.replaceAll("[^\\p{L}\\p{N} ]", " ").strip().replaceAll("\\s+", " ");
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    String words = words(query.combined());
    if (words.isEmpty()) return List.of();
    StringBuilder filter = new StringBuilder();
    if (query.yearFrom() != null) filter.append(" FILTER(YEAR(?date) >= ").append(query.yearFrom()).append(")");
    if (query.yearTo() != null) filter.append(" FILTER(YEAR(?date) <= ").append(query.yearTo()).append(")");
    String sparql = "PREFIX cdm: <http://publications.europa.eu/ontology/cdm#> SELECT DISTINCT ?celex ?title ?date "
        + "WHERE { ?work cdm:resource_legal_id_celex ?celex . ?exp cdm:expression_belongs_to_work ?work . "
        + "?exp cdm:expression_uses_language " + ENGLISH + " . ?exp cdm:expression_title ?title . "
        + "OPTIONAL { ?work cdm:work_date_document ?date } ?title bif:contains \"'" + words + "'\" ."
        + filter + " } ORDER BY DESC(?date) LIMIT " + query.limit() + " OFFSET " + query.offset();
    URI uri = URI.create(base + "?query=" + CatalogHttp.encode(sparql));
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode row : http.json(uri, "application/sparql-results+json", Map.of()).path("results").path("bindings")) {
      String celex = Connectors.text(row.path("celex").path("value"));
      String title = Connectors.text(row.path("title").path("value"));
      if (title.isBlank() || !celex.matches("[0-9A-Za-z()./_-]{3,60}")) continue;
      String date = Connectors.text(row.path("date").path("value"));
      entries.add(CatalogEntry.of(source(), celex, title, List.of(), Connectors.year(date),
          "CELEX " + celex + (date.isBlank() ? "" : " · " + date),
          "https://eur-lex.europa.eu/legal-content/EN/TXT/?uri=CELEX:" + CatalogHttp.encode(celex),
          CatalogEntry.ImportKind.TEXT, celex));
    }
    return entries;
  }
}

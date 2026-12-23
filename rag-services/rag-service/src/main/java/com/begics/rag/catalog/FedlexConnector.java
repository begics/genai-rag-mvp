package com.begics.rag.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * Swiss federal legal acts from Fedlex's SPARQL endpoint (Jolux ontology), matched on the German title or SR number.
 * Search words are reduced to letters, digits, dots, and spaces so they cannot alter the SPARQL query.
 */
final class FedlexConnector implements CatalogConnector {
  static final Pattern SR_NUMBER = Pattern.compile("\\d{1,3}(?:\\.\\d{1,4}){0,4}");
  private static final String GERMAN = "<http://publications.europa.eu/resource/authority/language/DEU>";
  private static final String IN_FORCE = "<https://fedlex.data.admin.ch/vocabulary/enforcement-status/0>";
  private final CatalogHttp http;
  private final URI base;

  FedlexConnector(CatalogHttp http, URI base) {
    this.http = http;
    this.base = base;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.FEDLEX;
  }

  static String words(String text) {
    return text.replaceAll("[^\\p{L}\\p{N}. ]", " ").strip().replaceAll("\\s+", " ");
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    String words = words(query.combined());
    if (words.isEmpty()) return List.of();
    String needle = words.toLowerCase(Locale.ROOT);
    StringBuilder filter = new StringBuilder();
    filter.append(" FILTER(CONTAINS(LCASE(STR(?title)), \"").append(needle)
        .append("\") || CONTAINS(STR(?sr), \"").append(needle).append("\"))");
    if (query.yearFrom() != null) filter.append(" FILTER(YEAR(?date) >= ").append(query.yearFrom()).append(")");
    if (query.yearTo() != null) filter.append(" FILTER(YEAR(?date) <= ").append(query.yearTo()).append(")");
    String sparql = "PREFIX jolux: <http://data.legilux.public.lu/resource/ontology/jolux#> "
        + "PREFIX skos: <http://www.w3.org/2004/02/skos/core#> "
        + "SELECT DISTINCT ?sr ?work ?title ?date WHERE { "
        + "?work a jolux:ConsolidationAbstract . "
        // Only acts in force: an import by SR number fetches the act in force, so a repealed one could not be imported.
        + "?work jolux:inForceStatus " + IN_FORCE + " . "
        + "?work jolux:classifiedByTaxonomyEntry/skos:notation ?sr . "
        + "?work jolux:isRealizedBy ?expr . "
        + "?expr jolux:language " + GERMAN + " . "
        + "?expr jolux:title ?title . "
        + "OPTIONAL { ?work jolux:dateDocument ?date }"
        + filter + " } ORDER BY DESC(?date) LIMIT " + query.limit() + " OFFSET " + query.offset();
    URI uri = URI.create(base + "?query=" + CatalogHttp.encode(sparql));
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode row : http.json(uri, "application/sparql-results+json", Map.of()).path("results").path("bindings")) {
      String sr = Connectors.text(row.path("sr").path("value"));
      String title = Connectors.text(row.path("title").path("value"));
      if (title.isBlank() || !SR_NUMBER.matcher(sr).matches()) continue;
      String date = Connectors.text(row.path("date").path("value"));
      String work = fedlexHttps(Connectors.text(row.path("work").path("value")));
      String url = work != null ? work : "https://www.fedlex.admin.ch/de/search?sr=" + CatalogHttp.encode(sr);
      entries.add(CatalogEntry.of(source(), sr, title, List.of("Swiss Confederation (Fedlex)"), Connectors.year(date),
          "SR " + sr + (date.isBlank() ? "" : " · " + date), url, CatalogEntry.ImportKind.TEXT, sr));
    }
    return entries;
  }

  private static String fedlexHttps(String value) {
    String https = Connectors.https(value);
    if (https == null) return null;
    try {
      String host = URI.create(https).getHost();
      if (host != null) {
        String lower = host.toLowerCase(Locale.ROOT);
        if (lower.equals("fedlex.admin.ch") || lower.endsWith(".fedlex.admin.ch")
            || lower.equals("fedlex.data.admin.ch") || lower.endsWith(".fedlex.data.admin.ch")) {
          return https;
        }
      }
    } catch (IllegalArgumentException ignored) {
      return null;
    }
    return null;
  }
}

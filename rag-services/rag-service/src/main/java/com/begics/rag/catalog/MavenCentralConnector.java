package com.begics.rag.catalog;

import java.net.URI;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** Maven Central artifacts. Link only; the year is that of the latest release. */
final class MavenCentralConnector implements CatalogConnector {
  private final CatalogHttp http;
  private final URI base;

  MavenCentralConnector(CatalogHttp http, URI base) {
    this.http = http;
    this.base = base;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.MAVEN_CENTRAL;
  }

  /** Central's search refuses several plain words; they are joined with AND, keeping only coordinate characters. */
  static String terms(String text) {
    return String.join(" AND ", java.util.Arrays.stream(text.split("[^A-Za-z0-9._-]+"))
        .filter(word -> !word.isBlank()).limit(8).toList());
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    String terms = terms(query.combined());
    if (terms.isEmpty()) return List.of();
    URI uri = URI.create(base + "?q=" + CatalogHttp.encode(terms) + "&rows=" + query.limit()
        + "&start=" + query.offset() + "&wt=json");
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode doc : http.json(uri).path("response").path("docs")) {
      String group = Connectors.text(doc.path("g"));
      String artifact = Connectors.text(doc.path("a"));
      if (!group.matches("[A-Za-z0-9._-]{1,200}") || !artifact.matches("[A-Za-z0-9._-]{1,200}")) continue;
      String version = Connectors.text(doc.path("latestVersion"));
      Integer year = doc.path("timestamp").isNumber()
          ? Instant.ofEpochMilli(doc.path("timestamp").longValue()).atZone(ZoneOffset.UTC).getYear() : null;
      String snippet = (version.isBlank() ? "" : "Latest version " + version)
          + (doc.path("p").isMissingNode() ? "" : " · " + Connectors.text(doc.path("p")));
      entries.add(CatalogEntry.of(source(), group + ":" + artifact, group + ":" + artifact, List.of(), year,
          snippet, "https://central.sonatype.com/artifact/" + group + "/" + artifact,
          CatalogEntry.ImportKind.NONE, null));
    }
    return entries;
  }
}

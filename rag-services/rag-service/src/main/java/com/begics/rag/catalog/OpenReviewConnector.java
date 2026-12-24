package com.begics.rag.catalog;

import java.net.URI;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * OpenReview (API v2) forum search: conference and workshop submissions, many of them on retrieval and RAG. Only
 * metadata: OpenReview has no importer here, so results link to their forum page.
 */
final class OpenReviewConnector implements CatalogConnector {
  private static final Pattern FORUM_ID = Pattern.compile("[A-Za-z0-9_-]{5,32}");
  private final CatalogHttp http;
  private final URI base;

  OpenReviewConnector(CatalogHttp http, URI base) {
    this.http = http;
    this.base = base;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.OPENREVIEW;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    URI uri = URI.create(base + "?term=" + CatalogHttp.encode(query.combined())
        + "&type=terms&content=all&source=forum&limit=" + query.limit() + "&offset=" + query.offset());
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode note : http.json(uri).path("notes")) {
      String forum = Connectors.text(note.path("forum"));
      JsonNode content = note.path("content");
      String title = value(content, "title");
      if (title.isBlank() || !FORUM_ID.matcher(forum).matches()) continue;
      List<String> authors = new ArrayList<>();
      content.path("authors").path("value").forEach(author -> {
        String name = Connectors.text(author);
        if (!name.isBlank()) authors.add(name);
      });
      String venue = value(content, "venue");
      String summary = value(content, "abstract");
      entries.add(CatalogEntry.of(CatalogSource.OPENREVIEW, forum, title, authors, year(note), venue.isBlank()
          ? summary : venue + " · " + summary, "https://openreview.net/forum?id=" + forum,
          CatalogEntry.ImportKind.NONE, null));
      if (entries.size() == query.limit()) break;
    }
    return entries;
  }

  /** OpenReview v2 wraps each content field as {@code {"value": ...}}. */
  private static String value(JsonNode content, String field) {
    return Connectors.text(content.path(field).path("value"));
  }

  /** The publication date, else the creation date, in epoch milliseconds. */
  private static Integer year(JsonNode note) {
    for (String field : List.of("pdate", "cdate")) {
      if (note.path(field).isNumber()) {
        return Instant.ofEpochMilli(note.path(field).asLong()).atZone(ZoneOffset.UTC).getYear();
      }
    }
    return null;
  }
}

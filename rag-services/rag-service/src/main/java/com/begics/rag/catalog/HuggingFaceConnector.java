package com.begics.rag.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** Hugging Face Papers search; its papers are arXiv papers and import by arXiv id. One page only. */
final class HuggingFaceConnector implements CatalogConnector {
  private final CatalogHttp http;
  private final URI base;

  HuggingFaceConnector(CatalogHttp http, URI base) {
    this.http = http;
    this.base = base;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.HUGGING_FACE;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    URI uri = URI.create(base + "?q=" + CatalogHttp.encode(query.combined()));
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode item : http.json(uri)) {
      JsonNode paper = item.path("paper");
      String id = Connectors.text(paper.path("id"));
      String title = Connectors.text(paper.path("title"));
      if (title.isBlank() || !id.matches("[0-9]{4}\\.[0-9]{4,5}")) continue;
      entries.add(CatalogEntry.of(CatalogSource.HUGGING_FACE, id, title, Connectors.names(paper.path("authors"), "name"),
          Connectors.year(Connectors.text(paper.path("publishedAt"))), Connectors.text(paper.path("summary")),
          "https://huggingface.co/papers/" + id, CatalogEntry.ImportKind.ARXIV, id));
      if (entries.size() == query.limit()) break;
    }
    return entries;
  }
}

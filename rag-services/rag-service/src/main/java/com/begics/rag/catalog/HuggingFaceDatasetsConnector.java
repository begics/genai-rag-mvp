package com.begics.rag.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * Hugging Face Hub datasets, most downloaded first: benchmarks and corpora for retrieval and RAG. Only metadata; one
 * page only (the Hub pages by cursor, not by offset).
 */
final class HuggingFaceDatasetsConnector implements CatalogConnector {
  private static final Pattern DATASET_ID = Pattern.compile("([A-Za-z0-9][A-Za-z0-9._-]{0,95}/)?[A-Za-z0-9][A-Za-z0-9._-]{0,95}");
  private final CatalogHttp http;
  private final URI base;

  HuggingFaceDatasetsConnector(CatalogHttp http, URI base) {
    this.http = http;
    this.base = base;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.HF_DATASETS;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    URI uri = URI.create(base + "?search=" + CatalogHttp.encode(query.combined()) + "&sort=downloads&direction=-1"
        + "&limit=" + query.limit() + "&full=false");
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode dataset : http.json(uri)) {
      String id = Connectors.text(dataset.path("id"));
      if (!DATASET_ID.matcher(id).matches() || dataset.path("private").asBoolean(false)
          || dataset.path("disabled").asBoolean(false)) {
        continue;
      }
      String author = Connectors.text(dataset.path("author"));
      long downloads = dataset.path("downloads").asLong(0);
      String description = Connectors.text(dataset.path("description"));
      entries.add(CatalogEntry.of(CatalogSource.HF_DATASETS, id, id, author.isBlank() ? List.of() : List.of(author),
          Connectors.year(Connectors.text(dataset.path("createdAt"))),
          downloads + " downloads" + (description.isBlank() ? "" : " · " + description),
          "https://huggingface.co/datasets/" + id, CatalogEntry.ImportKind.NONE, null));
      if (entries.size() == query.limit()) break;
    }
    return entries;
  }
}

package com.begics.rag.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** OpenAlex works: open-access works, or dissertations for the theses source. Results with a DOI import by DOI. */
final class OpenAlexConnector implements CatalogConnector {
  private final CatalogHttp http;
  private final URI base;
  private final boolean theses;

  OpenAlexConnector(CatalogHttp http, URI base, boolean theses) {
    this.http = http;
    this.base = base;
    this.theses = theses;
  }

  @Override
  public CatalogSource source() {
    return theses ? CatalogSource.OPENALEX_THESES : CatalogSource.OPENALEX;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    List<String> filters = new ArrayList<>();
    filters.add(theses ? "type:dissertation" : "is_oa:true");
    if (query.yearFrom() != null) filters.add("from_publication_date:" + query.yearFrom() + "-01-01");
    if (query.yearTo() != null) filters.add("to_publication_date:" + query.yearTo() + "-12-31");
    if (!query.author().isEmpty()) filters.add("raw_author_name.search:" + query.author().replace(",", " "));
    String search = query.topic().isEmpty() ? "" : "&search=" + CatalogHttp.encode(query.topic());
    URI uri = URI.create(base + "?filter=" + CatalogHttp.encode(String.join(",", filters)) + search
        + "&per-page=" + query.limit() + "&page=" + query.page());
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode work : http.json(uri).path("results")) {
      String doi = Connectors.doi(Connectors.text(work.path("doi")));
      List<String> authors = new ArrayList<>();
      for (JsonNode authorship : work.path("authorships")) {
        String name = Connectors.text(authorship.path("author").path("display_name"));
        if (!name.isBlank()) authors.add(name);
      }
      String url = Connectors.firstHttps(doi == null ? null : "https://doi.org/" + doi,
          Connectors.text(work.path("primary_location").path("landing_page_url")),
          Connectors.text(work.path("open_access").path("oa_url")), Connectors.text(work.path("id")));
      String title = Connectors.text(work.path("display_name"));
      if (url == null || title.isBlank()) continue;
      entries.add(CatalogEntry.of(source(), Connectors.text(work.path("id")), title, authors,
          Connectors.year(work.path("publication_year")), "", url,
          CatalogEntry.ImportKind.DOI, doi));
    }
    return entries;
  }
}

package com.begics.rag.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** GitHub repositories; the licence is shown when the repository states one. Link only. */
final class GitHubConnector implements CatalogConnector {
  private final CatalogHttp http;
  private final URI base;

  GitHubConnector(CatalogHttp http, URI base) {
    this.http = http;
    this.base = base;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.GITHUB;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    String search = query.topic();
    if (!query.author().isEmpty() && query.author().matches("[A-Za-z0-9-]{1,39}")) search = (search + " user:" + query.author()).strip();
    else if (!query.author().isEmpty()) search = query.combined();
    if (query.yearFrom() != null || query.yearTo() != null) {
      search += " created:" + (query.yearFrom() == null ? "*" : query.yearFrom() + "-01-01") + ".."
          + (query.yearTo() == null ? "*" : query.yearTo() + "-12-31");
    }
    URI uri = URI.create(base + "?q=" + CatalogHttp.encode(search.strip()) + "&per_page=" + query.limit()
        + "&page=" + query.page());
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode repo : http.json(uri).path("items")) {
      String name = Connectors.text(repo.path("full_name"));
      String url = Connectors.https(Connectors.text(repo.path("html_url")));
      if (name.isBlank() || url == null || !url.startsWith("https://github.com/")) continue;
      String licence = Connectors.text(repo.path("license").path("spdx_id"));
      String description = Connectors.text(repo.path("description"));
      entries.add(CatalogEntry.of(CatalogSource.GITHUB, name, name, List.of(Connectors.text(repo.path("owner").path("login"))),
          Connectors.year(Connectors.text(repo.path("created_at"))),
          (licence.isBlank() || "NOASSERTION".equals(licence) ? "No licence stated. " : "Licence: " + licence + ". ")
              + description, url, CatalogEntry.ImportKind.NONE, null));
    }
    return entries;
  }
}

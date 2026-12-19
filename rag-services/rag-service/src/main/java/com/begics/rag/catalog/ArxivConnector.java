package com.begics.rag.catalog;

import com.begics.rag.preparation.scholarly.ArxivAtom;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/** arXiv's search API; results import by arXiv id. Requests are spaced as arXiv asks. */
final class ArxivConnector implements CatalogConnector {
  private final CatalogHttp http;
  private final URI base;
  private final RequestSpacing spacing;

  ArxivConnector(CatalogHttp http, URI base, RequestSpacing spacing) {
    this.http = http;
    this.base = base;
    this.spacing = spacing;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.ARXIV;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    List<String> parts = new ArrayList<>();
    if (!query.topic().isEmpty()) parts.add("all:\"" + query.topic().replace("\"", " ") + "\"");
    if (!query.author().isEmpty()) parts.add("au:\"" + query.author().replace("\"", " ") + "\"");
    if (query.yearFrom() != null || query.yearTo() != null) {
      int from = query.yearFrom() == null ? 1991 : query.yearFrom();
      int to = query.yearTo() == null ? 2999 : query.yearTo();
      parts.add("submittedDate:[" + from + "01010000 TO " + to + "12312359]");
    }
    spacing.await();
    URI uri = URI.create(base + "?search_query=" + CatalogHttp.encode(String.join(" AND ", parts))
        + "&start=" + query.offset() + "&max_results=" + query.limit());
    List<CatalogEntry> entries = new ArrayList<>();
    for (ArxivAtom.Paper paper : ArxivAtom.papers(http.xml(uri))) {
      entries.add(CatalogEntry.of(CatalogSource.ARXIV, paper.arxivId(), paper.title(), paper.authors(), paper.year(),
          paper.summary(), "https://arxiv.org/abs/" + paper.arxivId(), CatalogEntry.ImportKind.ARXIV, paper.arxivId()));
    }
    return entries;
  }
}

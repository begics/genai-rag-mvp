package com.begics.rag.catalog;

import java.util.List;

/**
 * One catalog result. {@code importKind} says how it can be imported into the Library ({@code ARXIV} or {@code DOI}
 * through the paper import, which checks the licence), or {@code NONE} when it can only be opened at its source.
 * {@code url} is always an https address. {@code alsoIn} lists other catalogs that returned the same work.
 */
public record CatalogEntry(CatalogSource source, String id, String title, List<String> authors, Integer year,
                           String snippet, String url, ImportKind importKind, String importId, List<String> alsoIn,
                           double score) {
  /** How a result can be imported: by arXiv id, by DOI, as an openly licensed text fetched by id, or not at all. */
  public enum ImportKind { ARXIV, DOI, TEXT, NONE }

  private static final int MAX_SNIPPET = 400;

  public CatalogEntry {
    if (source == null || title == null || title.isBlank()) throw new IllegalArgumentException("A result needs a title");
    if (url == null || !url.startsWith("https://")) throw new IllegalArgumentException("A result needs an https link");
    title = text(title, 300);
    authors = authors == null ? List.of() : authors.stream().map(name -> text(name, 120))
        .filter(name -> !name.isEmpty()).limit(10).toList();
    snippet = snippet == null ? "" : text(snippet, MAX_SNIPPET);
    importKind = importKind == null || importId == null || importId.isBlank() ? ImportKind.NONE : importKind;
    importId = importKind == ImportKind.NONE ? null : importId.strip();
    alsoIn = alsoIn == null ? List.of() : List.copyOf(alsoIn);
    id = id == null ? "" : id;
  }

  public static CatalogEntry of(CatalogSource source, String id, String title, List<String> authors, Integer year,
                                String snippet, String url, ImportKind kind, String importId) {
    return new CatalogEntry(source, id, title, authors, year, snippet, url, kind, importId, List.of(), 0);
  }

  public CatalogEntry ranked(double newScore, List<String> others) {
    return new CatalogEntry(source, id, title, authors, year, snippet, url, importKind, importId, others, newScore);
  }

  /** Removes markup and control characters and collapses spaces; long text is cut with an ellipsis. */
  static String text(String value, int max) {
    if (value == null) return "";
    String plain = value.replaceAll("(?s)<[^>]*>", " ")
        .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&#39;", "'").replace("&#039;", "'").replace("&nbsp;", " ")
        .replaceAll("\\p{Cntrl}", " ").strip().replaceAll("\\s+", " ");
    return plain.length() <= max ? plain : plain.substring(0, max).strip() + "…";
  }
}

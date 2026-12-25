package com.begics.rag.catalog;

import java.net.URI;
import java.util.Locale;

/**
 * One catalog search: a topic, an optional author and year range, how many results per source and which page.
 * {@code siteUrl} is the https page the webpage source reads; null otherwise.
 */
public record CatalogQuery(String topic, String author, Integer yearFrom, Integer yearTo, int limit, int page,
                           URI siteUrl) {
  public static final int MAX_LIMIT = 10;
  public static final int MAX_PAGE = 20;
  private static final int MAX_TEXT = 300;

  public CatalogQuery {
    topic = clean(topic);
    author = clean(author);
    // A webpage is read by its address alone; every other source needs something to search for.
    if (siteUrl == null && topic.isEmpty() && author.isEmpty()) throw new IllegalArgumentException("Enter a topic or an author");
    if (limit < 1 || limit > MAX_LIMIT) throw new IllegalArgumentException("Results per source must be 1 to " + MAX_LIMIT);
    if (page < 1 || page > MAX_PAGE) throw new IllegalArgumentException("Page must be 1 to " + MAX_PAGE);
    if (yearFrom != null && (yearFrom < 1000 || yearFrom > 2999)) throw new IllegalArgumentException("Year from is not a year");
    if (yearTo != null && (yearTo < 1000 || yearTo > 2999)) throw new IllegalArgumentException("Year to is not a year");
    if (yearFrom != null && yearTo != null && yearFrom > yearTo) throw new IllegalArgumentException("Year from is after year to");
    if (siteUrl != null && (!"https".equalsIgnoreCase(siteUrl.getScheme()) || siteUrl.getHost() == null
        || siteUrl.getUserInfo() != null)) {
      throw new IllegalArgumentException("The webpage must be an https address");
    }
  }

  private static String clean(String value) {
    if (value == null) return "";
    String text = value.replaceAll("\\p{Cntrl}", " ").strip().replaceAll("\\s+", " ");
    if (text.length() > MAX_TEXT) throw new IllegalArgumentException("The search text is too long");
    return text;
  }

  /** Topic and author together, for catalogs with one search field. */
  public String combined() {
    return (topic + " " + author).strip();
  }

  public int offset() {
    return (page - 1) * limit;
  }

  public boolean inYears(Integer year) {
    if (yearFrom == null && yearTo == null) return true;
    if (year == null) return false;
    return (yearFrom == null || year >= yearFrom) && (yearTo == null || year <= yearTo);
  }

  /** Lower-case words of at least three characters, for catalogs that match terms locally. */
  public java.util.List<String> terms() {
    return java.util.Arrays.stream(combined().toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+"))
        .filter(word -> word.length() >= 3).distinct().toList();
  }
}

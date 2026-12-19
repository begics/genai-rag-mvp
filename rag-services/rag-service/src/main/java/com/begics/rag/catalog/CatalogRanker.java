package com.begics.rag.catalog;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Merges results from several catalogs into one list. The same work found in several catalogs (same DOI, same arXiv
 * id, or the same normalised title and year) becomes one entry that lists the others; the order is reciprocal rank
 * fusion over each catalog's own ranking, so a work several catalogs rank highly comes first.
 */
final class CatalogRanker {
  static final double RRF_K = 10.0;

  private CatalogRanker() {}

  static List<CatalogEntry> rank(List<List<CatalogEntry>> perSource) {
    Map<String, Accumulator> merged = new LinkedHashMap<>();
    for (List<CatalogEntry> results : perSource) {
      for (int rank = 0; rank < results.size(); rank++) {
        CatalogEntry entry = results.get(rank);
        double rrf = 1.0 / (RRF_K + rank + 1);
        Accumulator existing = null;
        for (String key : keys(entry)) {
          existing = merged.get(key);
          if (existing != null) break;
        }
        if (existing == null) {
          existing = new Accumulator(entry);
        } else {
          existing.add(entry);
        }
        existing.score += rrf;
        for (String key : keys(entry)) merged.putIfAbsent(key, existing);
      }
    }
    List<Accumulator> unique = new ArrayList<>(new LinkedHashSet<>(merged.values()));
    unique.sort(Comparator.comparingDouble((Accumulator a) -> a.score).reversed());
    return unique.stream().map(Accumulator::result).toList();
  }

  /** Identities of a work: its DOI, its arXiv id, and its normalised title with year. */
  static List<String> keys(CatalogEntry entry) {
    List<String> keys = new ArrayList<>(3);
    if (entry.importKind() == CatalogEntry.ImportKind.DOI) keys.add("doi:" + entry.importId().toLowerCase(Locale.ROOT));
    if (entry.importKind() == CatalogEntry.ImportKind.ARXIV) keys.add("arxiv:" + entry.importId().toLowerCase(Locale.ROOT));
    String title = entry.title().toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    if (title.length() >= 12) keys.add("title:" + title + ":" + (entry.year() == null ? "" : entry.year()));
    if (keys.isEmpty()) keys.add("url:" + entry.url());
    return keys;
  }

  private static final class Accumulator {
    private CatalogEntry primary;
    private final Set<String> sources = new LinkedHashSet<>();
    private double score;

    Accumulator(CatalogEntry entry) {
      primary = entry;
      sources.add(entry.source().label());
    }

    /** An importable entry wins over a link-only one; missing authors and years are filled from the other. */
    void add(CatalogEntry other) {
      sources.add(other.source().label());
      boolean switchPrimary = primary.importKind() == CatalogEntry.ImportKind.NONE
          && other.importKind() != CatalogEntry.ImportKind.NONE;
      CatalogEntry winner = switchPrimary ? other : primary;
      CatalogEntry loser = switchPrimary ? primary : other;
      primary = new CatalogEntry(winner.source(), winner.id(), winner.title(),
          winner.authors().isEmpty() ? loser.authors() : winner.authors(),
          winner.year() == null ? loser.year() : winner.year(),
          winner.snippet().isEmpty() ? loser.snippet() : winner.snippet(),
          winner.url(), winner.importKind(), winner.importId(), List.of(), 0);
    }

    CatalogEntry result() {
      List<String> others = sources.stream().filter(label -> !label.equals(primary.source().label())).toList();
      return primary.ranked(Math.round(score * 10_000) / 10_000.0, others);
    }
  }
}

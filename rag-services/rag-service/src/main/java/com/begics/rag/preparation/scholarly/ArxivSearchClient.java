package com.begics.rag.preparation.scholarly;

import com.begics.rag.contract.ApiModels;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;

/**
 * Suggests arXiv papers for a keyword search through arXiv's Atom search API. Only the keyword search is sent; the
 * call has a fixed time budget and every failure (busy, slow, malformed) yields no suggestions. Requests are spaced
 * like the import's, and a request that would have to wait is skipped instead.
 */
public final class ArxivSearchClient {
  private static final Logger log = LoggerFactory.getLogger(ArxivSearchClient.class);
  private static final int MAX_RESULTS = 5;
  private static final int MAX_TERMS = 6;
  private static final int MAX_RESPONSE_BYTES = 1_048_576;

  private final SafeHttpFetcher fetcher;
  private final URI searchBase;
  private final Duration budget;
  private final long intervalNanos;
  private long nextRequestNanos = System.nanoTime();

  public ArxivSearchClient(SafeHttpFetcher fetcher, URI searchBase, Duration budget, Duration interval) {
    this.fetcher = fetcher;
    this.searchBase = searchBase;
    this.budget = budget;
    this.intervalNanos = interval.toNanos();
  }

  public List<ApiModels.PaperSuggestion> suggest(String searchQuery) {
    String query = query(searchQuery);
    if (query.isEmpty() || !takeSlot()) return List.of();
    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      Future<List<ApiModels.PaperSuggestion>> result = executor.submit(() -> search(query));
      try {
        return result.get(budget.toMillis(), TimeUnit.MILLISECONDS);
      } catch (java.util.concurrent.TimeoutException slow) {
        result.cancel(true);
        log.info("arXiv suggestions skipped: no answer within {}", budget);
        return List.of();
      } catch (InterruptedException interrupted) {
        result.cancel(true);
        Thread.currentThread().interrupt();
        return List.of();
      } catch (java.util.concurrent.ExecutionException failure) {
        log.info("arXiv suggestions skipped: {}", failure.getCause().getClass().getSimpleName());
        return List.of();
      }
    }
  }

  /** At most six significant words, each required; only letters, digits and hyphens are kept. */
  static String query(String searchQuery) {
    if (searchQuery == null) return "";
    LinkedHashSet<String> terms = new LinkedHashSet<>();
    for (String word : searchQuery.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}-]+")) {
      String term = word.replaceAll("^-+|-+$", "");
      if (term.length() >= 3) terms.add(term);
      if (terms.size() == MAX_TERMS) break;
    }
    return String.join(" AND ", terms.stream().map(term -> "all:" + term).toList());
  }

  private synchronized boolean takeSlot() {
    long now = System.nanoTime();
    if (nextRequestNanos > now) return false;
    nextRequestNanos = now + intervalNanos;
    return true;
  }

  private List<ApiModels.PaperSuggestion> search(String query) {
    URI uri = URI.create(searchBase + "?search_query=" + URLEncoder.encode(query, StandardCharsets.UTF_8)
        + "&start=0&max_results=" + MAX_RESULTS);
    var body = new ByteArrayOutputStream();
    var response = fetcher.get(uri, "application/atom+xml, application/xml", MAX_RESPONSE_BYTES, body);
    if (response.status() != 200) {
      log.info("arXiv suggestions skipped: status {}", response.status());
      return List.of();
    }
    return parse(ArxivClient.parse(body.toByteArray()));
  }

  static List<ApiModels.PaperSuggestion> parse(Document document) {
    List<ApiModels.PaperSuggestion> papers = new ArrayList<>();
    for (ArxivAtom.Paper paper : ArxivAtom.papers(document)) {
      if (papers.size() == MAX_RESULTS) break;
      papers.add(new ApiModels.PaperSuggestion(paper.arxivId(), limit(paper.title(), 300),
          paper.authors().stream().limit(5).toList(), paper.year()));
    }
    return papers;
  }

  private static String limit(String value, int max) {
    return value.length() <= max ? value : value.substring(0, max).strip() + "…";
  }
}

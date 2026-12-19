package com.begics.rag.catalog;

import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Asks the chosen catalogs at once, each within a time budget, reports each one's results or failure as soon as it
 * is known, and returns the merged and ranked list. A slow or failing catalog never stops the others.
 */
public class CatalogSearchService {
  private static final Logger log = LoggerFactory.getLogger(CatalogSearchService.class);

  /** Receives progress while a search runs. */
  public interface Listener {
    void results(CatalogSource source, List<CatalogEntry> entries);

    void failed(CatalogSource source, String reason);
  }

  private final Map<CatalogSource, CatalogConnector> connectors = new EnumMap<>(CatalogSource.class);
  private final Duration budget;

  CatalogSearchService(List<CatalogConnector> connectors, Duration budget) {
    connectors.forEach(connector -> this.connectors.put(connector.source(), connector));
    this.budget = budget;
  }

  public List<CatalogSource> available() {
    return List.copyOf(connectors.keySet());
  }

  public List<CatalogEntry> search(List<CatalogSource> sources, CatalogQuery query, Listener listener) {
    List<CatalogSource> asked = sources.stream()
        .filter(connectors::containsKey)
        .filter(source -> source != CatalogSource.WEBPAGE || query.siteUrl() != null)
        .filter(source -> query.page() == 1 || !CatalogSource.PAGED_ONCE.contains(source))
        .toList();
    List<List<CatalogEntry>> perSource = new ArrayList<>();
    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      CompletionService<Answer> completion = new ExecutorCompletionService<>(executor);
      List<Future<Answer>> futures = new ArrayList<>();
      for (CatalogSource source : asked) {
        futures.add(completion.submit(() -> ask(source, query)));
      }
      long deadline = System.nanoTime() + budget.toNanos();
      int pending = futures.size();
      while (pending > 0) {
        long wait = deadline - System.nanoTime();
        Future<Answer> done = wait > 0 ? completion.poll(wait, TimeUnit.NANOSECONDS) : null;
        if (done == null) break;
        pending--;
        Answer answer = done.get();
        if (answer.failure != null) {
          listener.failed(answer.source, answer.failure);
        } else {
          listener.results(answer.source, answer.entries);
          perSource.add(answer.entries);
        }
      }
      for (int i = 0; i < futures.size(); i++) {
        if (!futures.get(i).isDone()) {
          futures.get(i).cancel(true);
          listener.failed(asked.get(i), "did not answer in time");
        }
      }
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    } catch (java.util.concurrent.ExecutionException impossible) {
      throw new IllegalStateException(impossible.getCause());
    }
    return CatalogRanker.rank(perSource);
  }

  private Answer ask(CatalogSource source, CatalogQuery query) {
    try {
      List<CatalogEntry> entries = connectors.get(source).search(query).stream()
          .filter(entry -> query.inYears(entry.year()) || source == CatalogSource.WEBPAGE
              || source == CatalogSource.WIKIPEDIA || source == CatalogSource.WIKISOURCE)
          .limit(query.limit())
          .toList();
      return new Answer(source, entries, null);
    } catch (CatalogHttp.CatalogUnavailableException unavailable) {
      return new Answer(source, List.of(), unavailable.getMessage());
    } catch (Exception failure) {
      if (Thread.currentThread().isInterrupted()) return new Answer(source, List.of(), "did not answer in time");
      log.info("Catalog {} failed: {}", source, failure.getClass().getSimpleName());
      return new Answer(source, List.of(), "could not be read");
    }
  }

  private record Answer(CatalogSource source, List<CatalogEntry> entries, String failure) {}
}

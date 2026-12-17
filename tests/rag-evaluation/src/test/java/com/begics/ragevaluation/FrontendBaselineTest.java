package com.begics.ragevaluation;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.Response;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Opt-in baseline of both frontends (RAG_FRONTEND_BASELINE=1). Both are served the way the image
 * overlay merges them (next first, legacy fallback) against the stubbed same-origin backend, so the
 * numbers cover requests, bytes and browser time only: the stub answers in well under a millisecond,
 * nothing is compressed or cached the way Nginx would, and no real provider is contacted. Prints
 * FE_BASELINE lines; asserts nothing about speed.
 */
@Tag("frontend")
@EnabledIfEnvironmentVariable(named = "RAG_FRONTEND_BASELINE", matches = "1")
class FrontendBaselineTest extends FrontendSmokeSupport {
  private static final int RUNS = 5;

  private record Sample(int requests, int apiRequests, long bytes, long apiBytes, double readyMs, double loadMs,
                        int domNodes) {}

  @Test
  void pageLoadsOfBothFrontends() {
    for (String path : List.of("/assistant", "/files", "/ops", "/how-it-works")) {
      for (int width : new int[] {1280, 375}) {
        for (String origin : List.of(baseUrl, nextBaseUrl)) {
          print(origin, path, width, "default stub library (3 files)", median(origin, path, width, 3, false));
        }
      }
    }
  }

  @Test
  void filesAndAssistantWithLargerLibraries() {
    for (int files : new int[] {0, 200, 2000}) {
      for (String path : List.of("/files", "/assistant")) {
        for (String origin : List.of(baseUrl, nextBaseUrl)) {
          print(origin, path, 1280, files + " files", median(origin, path, 1280, files, false));
        }
      }
    }
  }

  @Test
  void renderCostAndPollingRequestsOnTheFilesPage() {
    for (int files : new int[] {200, 2000}) {
      for (String origin : List.of(baseUrl, nextBaseUrl)) {
        List<Double> renders = new ArrayList<>();
        Page current = open(origin, "/files", 1280, files, false, new CopyOnWriteArrayList<>());
        for (int i = 0; i < RUNS; i++) {
          renders.add(((Number) current.evaluate(
              "() => { const t = performance.now(); renderFiles(); return performance.now() - t; }")).doubleValue());
        }
        Collections.sort(renders);
        System.out.printf("FE_BASELINE | %s | /files | renderFiles() with %d files | median %.1f ms%n",
            label(origin), files, renders.get(RUNS / 2));
        current.close();

        List<String> calls = new CopyOnWriteArrayList<>();
        Page polling = open(origin, "/files", 1280, files, true, calls);
        calls.clear();
        polling.waitForTimeout(10_000);
        System.out.printf("FE_BASELINE | %s | /files | %d files, one PROCESSING | %d API requests in 10 s%n",
            label(origin), files, calls.size());
        polling.close();
      }
    }
  }

  private Sample median(String origin, String path, int width, int files, boolean active) {
    List<Sample> samples = new ArrayList<>();
    for (int i = 0; i < RUNS; i++) {
      List<String> calls = new CopyOnWriteArrayList<>();
      List<long[]> sizes = new CopyOnWriteArrayList<>();
      Page current = open(origin, path, width, files, active, calls, sizes);
      double ready = ((Number) current.evaluate("() => window.__readyAt || -1")).doubleValue();
      double load = ((Number) current.evaluate(
          "() => { const n = performance.getEntriesByType('navigation')[0]; return n.loadEventEnd; }")).doubleValue();
      int nodes = ((Number) current.evaluate("() => document.getElementsByTagName('*').length")).intValue();
      long total = sizes.stream().mapToLong(s -> s[0]).sum();
      long api = sizes.stream().filter(s -> s[1] == 1).mapToLong(s -> s[0]).sum();
      samples.add(new Sample(sizes.size(), calls.size(), total, api, ready, load, nodes));
      current.close();
    }
    samples.sort(java.util.Comparator.comparingDouble(Sample::readyMs));
    return samples.get(RUNS / 2);
  }

  private Page open(String origin, String path, int width, int files, boolean active, List<String> calls) {
    return open(origin, path, width, files, active, calls, new CopyOnWriteArrayList<>());
  }

  private Page open(String origin, String path, int width, int files, boolean active, List<String> calls,
                    List<long[]> sizes) {
    Page opened = context.newPage();
    opened.setViewportSize(width, 812);
    if (files != 3) {
      opened.route("**/api/storage", route -> route.fulfill(new com.microsoft.playwright.Route.FulfillOptions()
          .setContentType("application/json").setBody(storage(files, active))));
      opened.route("**/api/indexing-jobs", route -> route.fulfill(new com.microsoft.playwright.Route.FulfillOptions()
          .setContentType("application/json").setBody(jobs(files, active))));
      opened.route("**/api/documents", route -> route.fulfill(new com.microsoft.playwright.Route.FulfillOptions()
          .setContentType("application/json").setBody(documents(files))));
    } else if (active) {
      throw new IllegalArgumentException("active requires a synthetic library");
    }
    opened.onRequest(request -> {
      if (request.url().contains("/api/")) calls.add(request.method() + " " + request.url());
    });
    opened.onResponse((Response response) -> {
      try {
        sizes.add(new long[] {response.body().length, response.url().contains("/api/") ? 1 : 0});
      } catch (RuntimeException ignored) {
        // Redirects and aborted requests have no body.
      }
    });
    opened.addInitScript("""
        (() => {
          const check = () => {
            const ready = location.pathname === '/files' || location.pathname === '/assistant'
              ? typeof isAuthenticated !== 'undefined' && isAuthenticated && typeof currentStorage !== 'undefined' && !!currentStorage
              : location.pathname === '/ops'
                ? !!document.getElementById('ops-workspace')?.value
                : document.readyState === 'complete';
            if (ready) window.__readyAt = performance.now(); else requestAnimationFrame(check);
          };
          requestAnimationFrame(check);
        })();
        """);
    opened.navigate(origin + path);
    if (path.equals("/files") || path.equals("/assistant")) {
      opened.waitForFunction("() => isAuthenticated && !!currentStorage");
    } else if (path.equals("/ops")) {
      opened.waitForFunction("() => !!document.getElementById('ops-workspace')?.value");
    }
    // Let in-flight requests finish so request and byte counts are complete.
    opened.waitForTimeout(700);
    return opened;
  }

  private static String storage(int files, boolean active) {
    StringBuilder body = new StringBuilder("{\"s3UsedBytes\":3500000,\"s3LimitBytes\":1000000000,"
        + "\"indexUsedBytes\":12000,\"indexLimitBytes\":1000000000,\"files\":[");
    for (int i = 0; i < files; i++) {
      String status = active && i == 0 ? "PROCESSING" : switch (i % 3) {
        case 0 -> "COMPLETED";
        case 1 -> "UPLOADED";
        default -> "AWAITING_APPROVAL";
      };
      boolean indexed = status.equals("COMPLETED");
      if (i > 0) body.append(',');
      body.append("{\"key\":\"").append(UPLOADS).append("file-").append(i).append(".pdf\",\"filename\":\"file-")
          .append(i).append(".pdf\",\"sizeBytes\":").append(100_000 + i).append(",\"indexed\":").append(indexed)
          .append(",\"indexable\":true,\"chunks\":").append(indexed ? 4 : 0).append(",\"indexedBytes\":")
          .append(indexed ? 12000 : 0).append(",\"status\":\"").append(status).append("\",\"stage\":\"")
          .append(status.equals("PROCESSING") ? "EXTRACTING" : status).append("\",\"errorMessage\":null}");
    }
    return body.append("]}").toString();
  }

  private static String jobs(int files, boolean active) {
    List<String> items = new ArrayList<>();
    for (int i = 0; i < files; i++) {
      boolean processing = active && i == 0;
      if (!processing && i % 3 != 2) continue;
      String status = processing ? "PROCESSING" : "AWAITING_APPROVAL";
      String id = String.format("aaaaaaaa-0000-0000-0000-%012d", i);
      items.add(JOB.formatted(id, UPLOADS + "file-" + i + ".pdf", status,
          processing ? "EXTRACTING" : "REVIEW_PENDING", "\"[]\"", "\"2026-01-01T10:01:00Z\"").replaceAll("\\s+", " "));
    }
    return "[" + String.join(",", items) + "]";
  }

  private static String documents(int files) {
    List<String> items = new ArrayList<>();
    for (int i = 0; i < files; i += 3) {
      items.add("{\"id\":\"doc-" + i + "\",\"source\":\"" + UPLOADS + "file-" + i + ".pdf\",\"chunks\":4}");
    }
    return "[" + String.join(",", items) + "]";
  }

  private static String label(String origin) {
    return origin.equals(baseUrl) ? "classic" : "next";
  }

  private static void print(String origin, String path, int width, String scenario, Sample sample) {
    System.out.printf("FE_BASELINE | %s | %s | %d px | %s | %d requests (%d API) | %.0f KB (%.0f KB API) | "
            + "ready %.0f ms | load event %.0f ms | %d DOM nodes%n",
        label(origin), path, width, scenario, sample.requests(), sample.apiRequests(), sample.bytes() / 1024.0,
        sample.apiBytes() / 1024.0, sample.readyMs(), sample.loadMs(), sample.domNodes());
  }
}

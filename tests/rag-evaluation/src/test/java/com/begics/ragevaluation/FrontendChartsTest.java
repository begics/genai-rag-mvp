package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Download;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The status chart, sortable columns and CSV export on Files, and the charts on Operations, in both clients. */
@Tag("frontend")
class FrontendChartsTest extends FrontendSmokeSupport {
  private void openFiles(String origin) {
    page.navigate(origin + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    page.evaluate("() => { if (typeof defaultLibraryView !== 'undefined') defaultLibraryView = false;"
        + " activeLibraryView = 'all'; renderFiles(); }");
  }

  private List<String> fileNames() {
    return page.locator("#file-rows tr .file-cell strong, #file-rows tr .file-name").allInnerTexts();
  }

  @Test
  void filesShowAStatusChartWithItsNumbersAndADataTableInBothClients() {
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      openFiles(origin);
      assertThat(page.locator("#status-chart")).isVisible();
      assertThat(page.locator("#status-chart .chart-legend")).containsText("Searchable 1");
      assertThat(page.locator("#status-chart .chart-legend")).containsText("Needs review 1");
      assertThat(page.locator("#status-chart .chart-legend")).containsText("Uploaded, not screened 1");
      assertThat(page.locator("#status-chart .chart-legend")).containsText("In progress 0");
      assertEquals(3, page.locator("#status-chart .chart-segment").count(), origin + " empty parts draw no segment");

      page.locator("#status-chart .chart-table-toggle").click();
      assertThat(page.locator("#status-chart .chart-table")).isVisible();
      assertThat(page.locator("#status-chart .chart-table tbody tr")).hasCount(5);
      assertThat(page.locator("#status-chart .chart-table tbody tr").first()).containsText("33 %");

      // Drawing the same numbers again keeps the chart: the open table and the focus on its button survive.
      page.locator("#status-chart .chart-table-toggle").focus();
      page.evaluate("() => { renderStats(currentStorage); renderStats(currentStorage); }");
      assertThat(page.locator("#status-chart .chart-table")).isVisible();
      assertThat(page.locator("#status-chart .chart-table-toggle")).isFocused();

      // New numbers redraw the chart, and the table the user opened stays open.
      page.evaluate("() => { const storage = structuredClone(currentStorage); storage.files[2].status = 'QUEUED';"
          + " renderStats(storage); }");
      assertThat(page.locator("#status-chart .chart-legend")).containsText("In progress 1");
      assertThat(page.locator("#status-chart .chart-table")).isVisible();
    }
  }

  @Test
  void filesCanBeSortedByTheSelectAndByTheColumnButtonsInBothClients() {
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      openFiles(origin);
      assertEquals(List.of("handbook.pdf", "contract.docx", "notes.txt"), fileNames(), origin + " server order");

      page.locator("#sort-select").selectOption("name-desc");
      assertEquals(List.of("notes.txt", "handbook.pdf", "contract.docx"), fileNames(), origin);
      assertThat(page.locator("[data-sort-column=name]")).hasAttribute("aria-sort", "descending");

      page.locator("#sort-select").selectOption("size-asc");
      assertEquals(List.of("notes.txt", "contract.docx", "handbook.pdf"), fileNames(), origin);

      page.locator("#sort-select").selectOption("status");
      assertEquals(List.of("contract.docx", "notes.txt", "handbook.pdf"), fileNames(),
          origin + " needs review first, searchable last");

      // The column button cycles name: A to Z, Z to A, server order.
      page.locator("[data-sort-toggle=name]").click();
      assertEquals(List.of("contract.docx", "handbook.pdf", "notes.txt"), fileNames(), origin);
      assertThat(page.locator("[data-sort-column=name]")).hasAttribute("aria-sort", "ascending");
      assertThat(page.locator("#sort-select")).hasValue("name-asc");
      page.locator("[data-sort-toggle=name]").click();
      page.locator("[data-sort-toggle=name]").click();
      assertEquals(List.of("handbook.pdf", "contract.docx", "notes.txt"), fileNames(), origin);
      assertThat(page.locator("[data-sort-column=name]")).hasAttribute("aria-sort", "none");
    }
  }

  private String exportCsv() {
    Download download = page.waitForDownload(() -> page.locator("#export-csv").click());
    try {
      return Files.readString(download.path(), StandardCharsets.UTF_8);
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  @Test
  void theLibraryExportsAsCsvWithTheCurrentFilterAndSortInBothClients() {
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      openFiles(origin);
      page.locator("#sort-select").selectOption("size-asc");
      String all = exportCsv();
      List<String> lines = all.replace("﻿", "").lines().toList();
      assertEquals("\"File\",\"Status\",\"Type\",\"Size (bytes)\",\"Searchable\",\"Chunks\",\"Error\"", lines.get(0), origin);
      assertEquals(4, lines.size(), origin);
      assertTrue(lines.get(1).startsWith("\"notes.txt\",\"Uploaded\""), origin + " follows the sort: " + lines.get(1));
      assertTrue(lines.get(3).startsWith("\"handbook.pdf\",\"Searchable\",\"Document · PDF\",\"2000000\",\"yes\",\"4\""),
          origin + " " + lines.get(3));

      page.locator("#search-input").fill("contract");
      List<String> filtered = exportCsv().replace("﻿", "").lines().toList();
      assertEquals(2, filtered.size(), origin + " exports only the files that match the filter");
      page.locator("#search-input").fill("");
    }
  }

  /** The export covers every matching file, not only the first window of rows that the page draws. */
  @Test
  void theExportCoversEveryMatchingFileNotOnlyTheRowsOnScreen() {
    StringBuilder files = new StringBuilder();
    for (int i = 1; i <= 130; i++) {
      if (i > 1) files.append(',');
      files.append(String.format("{\"key\":\"%sdoc-%03d.txt\",\"filename\":\"doc-%03d.txt\",\"sizeBytes\":%d,"
          + "\"indexed\":false,\"indexable\":true,\"chunks\":0,\"indexedBytes\":0,\"status\":\"UPLOADED\","
          + "\"stage\":null,\"errorMessage\":null}", UPLOADS, i, i, i * 10));
    }
    page.route("**/api/storage", route -> route.fulfill(new com.microsoft.playwright.Route.FulfillOptions()
        .setContentType("application/json").setBody("{\"s3UsedBytes\":0,\"s3LimitBytes\":1000000000,"
            + "\"indexUsedBytes\":0,\"indexLimitBytes\":1000000000,\"files\":[" + files + "]}")));
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      openFiles(origin);
      assertEquals(100, page.locator("#file-rows tr").count(), origin + " the page draws one window");
      page.locator("#sort-select").selectOption("size-desc");
      List<String> lines = exportCsv().replace("\ufeff", "").lines().toList();
      assertEquals(131, lines.size(), origin);
      assertTrue(lines.get(1).startsWith("\"doc-130.txt\""), origin + " " + lines.get(1));
    }
  }

  @Test
  void aFileNameThatLooksLikeAFormulaIsExportedAsPlainText() {
    page.route("**/api/storage", route -> route.fulfill(new com.microsoft.playwright.Route.FulfillOptions()
        .setContentType("application/json").setBody("{\"s3UsedBytes\":0,\"s3LimitBytes\":1000000000,"
            + "\"indexUsedBytes\":0,\"indexLimitBytes\":1000000000,\"files\":[{\"key\":\"" + UPLOADS
            + "x.txt\",\"filename\":\"=HYPERLINK(\\\"http://x\\\").txt\",\"sizeBytes\":5,\"indexed\":false,"
            + "\"indexable\":true,\"chunks\":0,\"indexedBytes\":0,\"status\":\"FAILED\",\"stage\":\"FAILED\","
            + "\"errorMessage\":\"+cmd, \\\"quoted\\\"\"}]}")));
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      openFiles(origin);
      List<String> lines = exportCsv().replace("﻿", "").lines().toList();
      assertTrue(lines.get(1).startsWith("\"'=HYPERLINK(\"\"http://x\"\").txt\",\"Failed\""), origin + " " + lines.get(1));
      assertTrue(lines.get(1).endsWith("\"'+cmd, \"\"quoted\"\"\""), origin + " " + lines.get(1));
    }
  }

  @Test
  void operationsShowTheJudgedScoresAsBarsWithADataTableInBothClients() {
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      page.navigate(origin + "/ops");
      assertThat(page.locator("#ops-quality-chart")).isVisible();
      assertThat(page.locator("#ops-quality-chart .chart-title")).hasText("AI-judged quality by criterion");
      assertThat(page.locator("#ops-quality-chart .chart-bar")).hasCount(3);
      assertThat(page.locator("#ops-quality-chart .chart-bar").nth(0)).containsText("Relevance");
      assertThat(page.locator("#ops-quality-chart .chart-bar").nth(0)).containsText("3.00");
      assertThat(page.locator("#ops-quality-chart .chart-bar").nth(1)).containsText("2.50");
      assertThat(page.locator("#ops-quality-chart .chart-bar").nth(2)).containsText("3.50");
      // The bars are drawn on a 0 to 4 scale.
      assertEquals("87.5%", page.locator("#ops-quality-chart .chart-bar").nth(2).locator(".chart-fill")
          .evaluate("element => element.style.width"), origin);
      page.locator("#ops-quality-chart .chart-table-toggle").click();
      assertThat(page.locator("#ops-quality-chart .chart-table tbody tr")).hasCount(3);
      assertThat(page.locator("#ops-quality-chart .chart-table")).containsText("Citation support");
    }
  }

  @Test
  void operationsShowOpenNotesAndFileOutcomesByStageInBothClients() {
    page.route("**/api/ops/incidents", route -> route.fulfill(new com.microsoft.playwright.Route.FulfillOptions()
        .setContentType("application/json").setBody("["
            + note("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaa1", "search", "Slow search")
            + "," + note("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaa2", "check", "Odd grounding")
            + "," + note("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaa3", "check", "Another grounding note") + "]")));
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      page.navigate(origin + "/ops");
      assertThat(page.locator("#incident-stage-chart")).isVisible();
      assertThat(page.locator("#incident-stage-chart .chart-bar")).hasCount(2);
      assertThat(page.locator("#incident-stage-chart .chart-bar").first()).containsText("check");
      assertThat(page.locator("#incident-stage-chart .chart-bar").first()).containsText("2");
      page.locator("#incident-stage-chart .chart-table-toggle").click();
      assertThat(page.locator("#incident-stage-chart .chart-table thead")).containsText("File outcomes");
      assertThat(page.locator("#incident-stage-chart .chart-table tbody tr").first()).containsText("check");
    }
  }

  private static String note(String id, String stage, String symptom) {
    return "{\"id\":\"" + id + "\",\"signalType\":null,\"signalId\":null,\"stage\":\"" + stage
        + "\",\"symptom\":\"" + symptom + "\",\"cause\":\"\",\"action\":\"\",\"verification\":\"\","
        + "\"followUp\":\"\",\"status\":\"OPEN\",\"updatedAt\":\"2026-01-01T00:00:00Z\"}";
  }
}

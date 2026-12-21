package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.LoadState;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Ask page: compare documents, one grounded question per document and column, limited to that document. */
@Tag("frontend")
class FrontendCompareTest extends FrontendSmokeSupport {
  private final List<String> asked = new CopyOnWriteArrayList<>();

  private void library() {
    page.route("**/api/storage", route -> route.fulfill(new Route.FulfillOptions().setContentType("application/json")
        .setBody("""
            {"s3UsedBytes":1,"s3LimitBytes":10,"indexUsedBytes":1,"indexLimitBytes":10,"files":[
             {"key":"%1$salpha.pdf","filename":"alpha.pdf","sizeBytes":1,"indexed":true,"indexable":true,"chunks":4,
              "indexedBytes":1,"status":"COMPLETED","stage":"COMPLETED","errorMessage":null},
             {"key":"%1$s<b>beta</b>.pdf","filename":"<b>beta</b>.pdf","sizeBytes":1,"indexed":true,"indexable":true,
              "chunks":4,"indexedBytes":1,"status":"COMPLETED","stage":"COMPLETED","errorMessage":null},
             {"key":"%1$sdraft.docx","filename":"draft.docx","sizeBytes":1,"indexed":false,"indexable":true,"chunks":0,
              "indexedBytes":0,"status":"UPLOADED","stage":null,"errorMessage":null}]}""".formatted(UPLOADS))));
    // The answer names the document it was limited to, so each cell shows which document answered it.
    page.route("**/api/query", route -> {
      String body = route.request().postData();
      asked.add(body);
      String document = body.contains("alpha.pdf") ? "Alpha" : "=Beta";
      route.fulfill(new Route.FulfillOptions().setContentType("application/json").setBody(
          "{\"answer\":\"" + document + " says so [1].\",\"sources\":[{\"documentId\":\"d\",\"source\":\"x.pdf\","
              + "\"chunk\":6,\"excerpt\":\"e\",\"pageNumber\":1}]}"));
    });
  }

  private void openCompare() {
    page.navigate(nextBaseUrl + "/assistant");
    assertThat(page.locator("#account-name")).hasText("smoke-user");
    page.waitForLoadState(LoadState.NETWORKIDLE);
    page.locator("#open-compare").click();
    assertThat(page.locator("#compare-dialog")).isVisible();
  }

  @Test
  void twoDocumentsAreComparedCellByCellAndExported() throws Exception {
    library();
    openCompare();
    var boxes = page.locator("#compare-documents input");
    assertThat(boxes).hasCount(2);
    assertThat(page.locator("#compare-run")).isDisabled();
    boxes.nth(0).check();
    boxes.nth(1).check();
    page.locator("#compare-columns").fill("Method, Findings, method");
    assertThat(page.locator("#compare-run")).hasText("Compare (4 questions)");

    page.locator("#compare-run").click();

    assertThat(page.locator("#compare-status")).hasText("Done: 4 questions answered.");
    var rows = page.locator("#compare-table tbody tr");
    assertThat(rows).hasCount(2);
    assertThat(rows.nth(0).locator("th")).hasText("alpha.pdf");
    assertThat(rows.nth(1).locator("th")).hasText("<b>beta</b>.pdf");
    assertThat(rows.nth(0).locator("td")).hasText(new String[] {"Alpha says so (passage 7).", "Alpha says so (passage 7)."});
    assertThat(page.locator("#compare-table b")).hasCount(0);
    assertEquals(4, asked.size());
    assertTrue(asked.stream().allMatch(body -> body.contains("\"sources\":[\"" + UPLOADS)), asked.toString());
    assertTrue(asked.stream().anyMatch(body -> body.contains("about \\\"Findings\\\"")), asked.toString());

    var download = page.waitForDownload(() -> page.locator("#compare-csv").click());
    assertEquals("comparison.csv", download.suggestedFilename());
    String csv = Files.readString(download.path());
    assertTrue(csv.startsWith("﻿\"Document\",\"Method\",\"Findings\"\r\n"), csv);
    assertTrue(csv.contains("\"'=Beta says so (passage 7).\""), csv);

    page.locator("#compare-memo").click();
    assertThat(page.locator("#compare-status")).hasText("Added to the memo.");
    assertThat(page.locator("#open-memo")).hasText("Memo (1)");

    page.keyboard().press("Escape");
    assertThat(page.locator("#compare-dialog")).isHidden();
    assertThat(page.locator("#open-compare")).isFocused();
    page.locator("#open-compare").click();
    assertThat(page.locator("#compare-status")).containsText("Last comparison");
    assertThat(page.locator("#compare-table tbody tr")).hasCount(2);
  }
}

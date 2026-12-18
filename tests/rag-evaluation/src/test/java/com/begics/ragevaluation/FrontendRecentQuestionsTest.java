package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The browser-only store of recent questions behind the Next client's side navigation. */
@Tag("frontend")
class FrontendRecentQuestionsTest extends FrontendSmokeSupport {
  @BeforeEach
  void openAssistant() {
    page.navigate(nextBaseUrl + "/assistant");
    page.waitForFunction("() => typeof RecentQuestions !== 'undefined'");
    page.evaluate("() => localStorage.clear()");
  }

  private String list(String workspace) {
    return String.valueOf(page.evaluate("w => JSON.stringify(RecentQuestions.list(w))", workspace));
  }

  @Test
  void keepsTheNewestFirstWithoutDuplicatesAndAtMostFifty() {
    page.evaluate("() => ['one', 'two', 'three'].forEach(q => RecentQuestions.remember('A', q))");
    assertEquals("[\"three\",\"two\",\"one\"]", list("A"));
    page.evaluate("() => RecentQuestions.remember('A', '  one  ')");
    assertEquals("[\"one\",\"three\",\"two\"]", list("A"));
    page.evaluate("() => { for (let i = 0; i < 60; i++) RecentQuestions.remember('A', 'q' + i); }");
    assertEquals(50, ((Number) page.evaluate("() => RecentQuestions.list('A').length")).intValue());
    assertEquals("q59", page.evaluate("() => RecentQuestions.list('A')[0]"));
  }

  @Test
  void trimsLongQuestionsAndIgnoresBlankOnes() {
    page.evaluate("() => { RecentQuestions.remember('A', 'x'.repeat(400)); RecentQuestions.remember('A', '   '); }");
    assertEquals(1, ((Number) page.evaluate("() => RecentQuestions.list('A').length")).intValue());
    assertEquals(300, ((Number) page.evaluate("() => RecentQuestions.list('A')[0].length")).intValue());
  }

  @Test
  void eachWorkspaceHasItsOwnHistoryAndClearingOneLeavesTheOthers() {
    page.evaluate("() => { RecentQuestions.remember('A', 'alpha'); RecentQuestions.remember('B', 'beta'); }");
    assertEquals("[\"alpha\"]", list("A"));
    assertEquals("[\"beta\"]", list("B"));
    page.evaluate("() => RecentQuestions.clear('A')");
    assertEquals("[]", list("A"));
    assertEquals("[\"beta\"]", list("B"));
    page.evaluate("() => RecentQuestions.remember(null, 'no workspace')");
    assertEquals("[\"no workspace\"]", String.valueOf(page.evaluate(
        "() => localStorage.getItem('rag-recent-questions:default')")));
  }

  @Test
  void survivesCorruptOrUnavailableStorage() {
    page.evaluate("() => localStorage.setItem('rag-recent-questions:A', '{not json')");
    assertEquals("[]", list("A"));
    page.evaluate("() => RecentQuestions.remember('A', 'after')");
    assertEquals("[\"after\"]", list("A"));
    page.evaluate("() => localStorage.setItem('rag-recent-questions:A', '{\"not\":\"a list\"}')");
    assertEquals("[]", list("A"));
    page.evaluate("""
        () => { const original = Storage.prototype.getItem;
                Storage.prototype.getItem = () => { throw new Error('blocked'); };
                window.__result = JSON.stringify(RecentQuestions.list('A'));
                RecentQuestions.remember('A', 'x');
                Storage.prototype.getItem = original; }
        """);
    assertEquals("[]", page.evaluate("() => window.__result"));
  }
}

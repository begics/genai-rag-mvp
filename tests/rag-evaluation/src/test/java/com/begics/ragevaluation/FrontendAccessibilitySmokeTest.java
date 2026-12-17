package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Structural accessibility rules checked on every main page of both frontends. */
@Tag("frontend")
class FrontendAccessibilitySmokeTest extends FrontendSmokeSupport {
  private static final String AUDIT = """
      () => {
        const problems = [];
        const name = element => (element.getAttribute('aria-label')
          || element.getAttribute('aria-labelledby') && element.getAttribute('aria-labelledby').split(' ')
              .map(id => document.getElementById(id)?.textContent || '').join(' ')
          || element.labels && Array.from(element.labels).map(label => label.textContent).join(' ')
          || element.textContent || element.getAttribute('title') || element.getAttribute('alt') || '').trim();
        if (!document.documentElement.lang) problems.push('html has no lang');
        if (!document.title.trim()) problems.push('page has no title');
        if (document.querySelectorAll('h1').length !== 1) {
          problems.push(`expected one h1, found ${document.querySelectorAll('h1').length}`);
        }
        const ids = new Map();
        document.querySelectorAll('[id]').forEach(element => ids.set(element.id, (ids.get(element.id) || 0) + 1));
        ids.forEach((count, id) => { if (count > 1) problems.push(`duplicate id ${id}`); });
        document.querySelectorAll('button, a[href], select, textarea, input:not([type=hidden])').forEach(element => {
          if (!name(element)) problems.push(`no accessible name: ${element.tagName.toLowerCase()}#${element.id || ''}.${element.className}`);
        });
        document.querySelectorAll('img').forEach(image => {
          if (!image.hasAttribute('alt')) problems.push(`img without alt: ${image.getAttribute('src')}`);
        });
        document.querySelectorAll('[aria-labelledby], [aria-describedby]').forEach(element => {
          for (const attribute of ['aria-labelledby', 'aria-describedby']) {
            for (const id of (element.getAttribute(attribute) || '').split(' ').filter(Boolean)) {
              if (!document.getElementById(id)) problems.push(`${attribute} points to missing #${id}`);
            }
          }
        });
        if (document.documentElement.scrollWidth > innerWidth) problems.push('horizontal overflow');
        return problems;
      }
      """;

  @Test
  void mainPagesOfBothFrontendsMeetStructuralAccessibilityRules() {
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      for (String path : List.of("/assistant", "/files", "/ops", "/how-it-works")) {
        for (int width : new int[] {375, 1280}) {
          page.setViewportSize(width, 812);
          page.navigate(origin + path);
          page.waitForLoadState();
          page.waitForTimeout(400);
          assertEquals(List.of(), page.evaluate(AUDIT), origin + path + " at " + width + "px");
        }
      }
    }
  }
}

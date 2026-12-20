package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DocumentTypeTest {

  @ParameterizedTest
  @CsvSource({
      "u/report.PDF, pdf", "u/a.csv, csv", "u/a.md, markdown", "u/a.txt, text",
      "u/brief.docx, docx", "u/budget.xlsx, xlsx", "u/slides.pptx, pptx",
      "u/novel.epub, epub", "u/hours.rtf, rtf", "u/page.html, html", "u/page.HTM, html", "u/facts.json, json",
      "u/talk.mp3, media", "u/photo.png, other", "u/noextension, other"})
  void eachSourceGetsTheTypeTheFileFilterOffers(String source, String type) {
    assertThat(IndexedChunkStore.documentType(source)).isEqualTo(type);
  }
}

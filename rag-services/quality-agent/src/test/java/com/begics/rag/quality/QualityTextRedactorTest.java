package com.begics.rag.quality;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class QualityTextRedactorTest {
  private final QualityTextRedactor redactor = new QualityTextRedactor();

  @Test
  void removesCommonContactAndPaymentDataBeforeEvaluation() {
    String redacted = redactor.redact("Contact a.person@example.org or +41 79 123 45 67; card 4111 1111 1111 1111.");

    assertThat(redacted).doesNotContain("a.person@example.org", "+41 79 123 45 67", "4111 1111 1111 1111")
        .contains("[REDACTED_EMAIL]", "[REDACTED_PHONE]", "[REDACTED_PAYMENT_CARD]");
  }

  @Test
  void preservesIsoDatesAndNonPaymentNumericIdentifiers() {
    String text = "Date 2026-12-11, identifier 1234567890123456";

    assertThat(redactor.redact(text)).isEqualTo(text);
  }
}
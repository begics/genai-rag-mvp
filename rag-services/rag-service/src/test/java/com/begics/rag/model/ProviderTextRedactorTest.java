package com.begics.rag.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ProviderTextRedactorTest {
  private final ProviderTextRedactor redactor = new ProviderTextRedactor();

  @Test
  void masksEmailsPhonesAndValidPaymentCardNumbers() {
    String result = redactor.redact(
        "Contact orbit.synthetic@example.test. Reach at +41 79 123 45 67. Card: 4111 1111 1111 1111.");

    assertThat(result).isEqualTo(
        "Contact [REDACTED_EMAIL]. Reach at [REDACTED_PHONE]. Card: [REDACTED_PAYMENT_CARD].");
  }

  @Test
  void leavesOrdinaryIdentifiersAndInvalidCardNumbersUnchanged() {
    String text = "Project ORBIT-731, release 2024, and reference 4111 1111 1111 1112.";

    assertThat(redactor.redact(text)).isEqualTo(text);
  }

  @Test
  void preservesIsoDatesWithoutDisablingPhoneRedaction() {
    String text = "Delivery date 2040-05-12; phone 079 123 45 67.";

    assertThat(redactor.redact(text)).isEqualTo("Delivery date 2040-05-12; phone [REDACTED_PHONE].");
  }

  @Test
  void handlesNullAndEmptyInput() {
    assertThat(redactor.redact(null)).isNull();
    assertThat(redactor.redact("")).isEmpty();
  }

  @Test
  void releasesFinishedWordsAtOnceAndHoldsBackTextThatCouldStillBecomeANumberOrAddress() {
    java.util.List<String> pieces = new java.util.ArrayList<>();
    ProviderTextRedactor.Incremental incremental = redactor.incremental(pieces::add);

    for (String delta : java.util.List.of("Call", " the", " desk", " at", " +41", " 79", " 123", " 45", " 67",
        " or", " write", " to", " orbit", ".synthetic", "@example", ".test", " today", ".")) {
      incremental.append(delta);
    }

    assertThat(incremental.finish())
        .isEqualTo("Call the desk at [REDACTED_PHONE] or write to [REDACTED_EMAIL] today.");
    assertThat(pieces).containsExactly(
        "Call ", "the ", "desk ", "at ", "[REDACTED_PHONE] or ", "write ", "to ", "[REDACTED_EMAIL] ", "today.");
  }

  @Test
  void redactsTheSameWhetherTextArrivesWholeOrInAnyPieces() {
    for (String text : java.util.List.of(
        "Contact orbit.synthetic@example.test. Reach at +41 79 123 45 67. Card: 4111 1111 1111 1111.",
        "Card 4111 1111 1111 1111 and then 4111-1111-1111-1111\nnext line 079 123 45 67",
        "(079) 123 45 67 is the desk; a.b+c@mail.example.org,\tthen (see below) 044 123 45 67.",
        "Delivery date 2040-05-12, phone 079 123 45 67.",
        "Project ORBIT-731, release 2024, reference 4111 1111 1111 1112 and 17 days.",
        "Numbers 12 34 56 78 90 12 34 56 78 run on, a@b.co ends",
        "  leading spaces, 4111 1111 1111 1111 trailing space ",
        "x) 12 34 and 5) 079 123 45 67\n\n+41 79 123 45 67")) {
      String expected = redactor.redact(text);

      StringBuilder characters = new StringBuilder();
      ProviderTextRedactor.Incremental byCharacter = redactor.incremental(characters::append);
      text.chars().forEach(character -> byCharacter.append(String.valueOf((char) character)));
      assertThat(byCharacter.finish()).as("by character: %s", text).isEqualTo(expected);
      assertThat(characters.toString()).isEqualTo(expected);

      for (int split = 0; split <= text.length(); split++) {
        ProviderTextRedactor.Incremental inTwo = redactor.incremental(piece -> {});
        inTwo.append(text.substring(0, split));
        inTwo.append(text.substring(split));
        assertThat(inTwo.finish()).as("split at %d: %s", split, text).isEqualTo(expected);
      }
    }
  }
}

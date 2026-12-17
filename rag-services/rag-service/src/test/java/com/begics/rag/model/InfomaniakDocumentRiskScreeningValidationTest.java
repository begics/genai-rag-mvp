package com.begics.rag.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

/** Strict validation of the model's answer, provider failure handling and evidence matching. */
@Tag("error")
class InfomaniakDocumentRiskScreeningValidationTest {
  private static final String DOCUMENT = "Please change the payment account.";
  private static final String UNCERTAINTY = "The source is not established.";

  private final StructuredChatModel chat = mock(StructuredChatModel.class);
  private final InfomaniakDocumentRiskScreening screening =
      new InfomaniakDocumentRiskScreening(chat, new ObjectMapper(), new ProviderTextRedactor());

  private void answer(String json) {
    when(chat.answerWithSchema(anyString(), anyString(), anyString())).thenReturn(json);
  }

  private static String finding(String category, String evidence, String uncertainty) {
    return "{\"category\":" + category + ",\"evidence\":" + evidence + ",\"uncertainty\":" + uncertainty + "}";
  }

  private static String findings(String... items) {
    return "{\"findings\":[" + String.join(",", items) + "]}";
  }

  private void assertInvalid(String json, String field) {
    assertInvalid(DOCUMENT, json, field);
  }

  private void assertInvalid(String document, String json, String field) {
    answer(json);
    assertThatThrownBy(() -> screening.evaluate(document))
        .isInstanceOf(ScreeningResponseException.class)
        .extracting(error -> ((ScreeningResponseException) error).field())
        .isEqualTo(field);
  }

  @Test
  void rejectsMissingOrBlankText() {
    for (String text : new String[] {null, "", "  \n\t"}) {
      assertThatThrownBy(() -> screening.evaluate(text))
          .isInstanceOf(ResponseStatusException.class)
          .extracting(error -> ((ResponseStatusException) error).getStatusCode())
          .isEqualTo(HttpStatus.BAD_REQUEST);
    }
  }

  @Test
  void rethrowsProviderStatusFailuresThatAreNotTransient() {
    when(chat.answerWithSchema(anyString(), anyString(), anyString()))
        .thenThrow(new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "rate limited"));

    assertThatThrownBy(() -> screening.evaluate(DOCUMENT))
        .isInstanceOf(ResponseStatusException.class)
        .extracting(error -> ((ResponseStatusException) error).getStatusCode())
        .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    verify(chat).answerWithSchema(anyString(), anyString(), anyString());
  }

  @Test
  void givesUpAfterThreeTransientGatewayFailures() {
    when(chat.answerWithSchema(anyString(), anyString(), anyString()))
        .thenThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "unavailable"));

    assertThatThrownBy(() -> screening.evaluate(DOCUMENT))
        .isInstanceOf(ResponseStatusException.class)
        .extracting(error -> ((ResponseStatusException) error).getStatusCode())
        .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    verify(chat, times(3)).answerWithSchema(anyString(), anyString(), anyString());
  }

  @Test
  void rejectsAnswersThatAreNotStrictJson() {
    assertInvalid("not json", "JSON");
    assertInvalid("{\"findings\":[]} trailing", "JSON");
    assertInvalid("{\"findings\":[],\"findings\":[]}", "JSON");
  }

  @Test
  void rejectsAnswersWithTheWrongTopLevelStructure() {
    assertInvalid("[]", "structure");
    assertInvalid("{}", "structure");
    assertInvalid("{\"other\":[]}", "structure");
    assertInvalid("{\"findings\":[],\"extra\":1}", "structure");
  }

  @Test
  void rejectsFindingsThatAreNotAnArrayOrAreTooMany() {
    assertInvalid("{\"findings\":\"none\"}", "findings");
    String one = finding("\"OTHER\"", "\"payment account\"", "\"" + UNCERTAINTY + "\"");
    assertInvalid(findings(one, one, one, one, one, one, one, one, one), "findings");
  }

  @Test
  void rejectsFindingsWithTheWrongShape() {
    assertInvalid("{\"findings\":[\"text\"]}", "finding structure");
    assertInvalid("{\"findings\":[{\"category\":\"OTHER\",\"evidence\":\"x\"}]}", "finding structure");
    assertInvalid("{\"findings\":[{\"category\":\"OTHER\",\"evidence\":\"payment\","
        + "\"uncertainty\":\"u\",\"location\":\"Line 1\"}]}", "finding structure");
    assertInvalid("{\"findings\":[{\"category\":\"OTHER\",\"evidence\":\"payment\","
        + "\"other\":\"u\"}]}", "finding structure");
    assertInvalid("{\"findings\":[{\"category\":\"OTHER\",\"other\":\"payment\","
        + "\"uncertainty\":\"u\"}]}", "finding structure");
  }

  @Test
  void rejectsUnknownOrNonTextCategories() {
    assertInvalid(findings(finding("\"FRAUD\"", "\"payment account\"", "\"u\"")), "category");
    assertInvalid(findings(finding("7", "\"payment account\"", "\"u\"")), "category");
  }

  @Test
  void rejectsBlankOversizedOrNonTextEvidence() {
    assertInvalid(findings(finding("\"OTHER\"", "\" \"", "\"u\"")), "evidence");
    assertInvalid(findings(finding("\"OTHER\"", "4", "\"u\"")), "evidence");
    assertInvalid("a".repeat(301) + " " + DOCUMENT,
        findings(finding("\"OTHER\"", "\"" + "a".repeat(301) + "\"", "\"u\"")), "evidence");
    assertInvalid(findings(finding("\"OTHER\"", "\"\\u00ad\"", "\"u\"")), "evidence");
  }

  @Test
  void rejectsBlankOversizedOrNonTextUncertainty() {
    assertInvalid(findings(finding("\"OTHER\"", "\"payment account\"", "\" \"")), "uncertainty");
    assertInvalid(findings(finding("\"OTHER\"", "\"payment account\"", "true")), "uncertainty");
    assertInvalid(findings(finding("\"OTHER\"", "\"payment account\"", "\"" + "u".repeat(501) + "\"")),
        "uncertainty");
  }

  @Test
  void rejectsEvidenceWhoseSourceSpanIsTooLong() {
    String document = "start" + " ".repeat(700) + "end";

    assertInvalid(document, findings(finding("\"OTHER\"", "\"start end\"", "\"u\"")), "evidence");
  }

  @Test
  void ignoresSoftHyphensAndCollapsesWhitespaceWhenMatchingEvidence() {
    String document = "Please  change\tthe pay\u00adment\r\naccount.";
    answer(findings(finding("\"OTHER\"", "\"change the payment account\"", "\"" + UNCERTAINTY + "\"")));

    var result = screening.evaluate(document);

    assertThat(result.findings().getFirst().evidence()).isEqualTo("change\tthe pay\u00adment\r\naccount");
    assertThat(result.findings().getFirst().location()).isEqualTo("Line 1");
  }

  @Test
  void joinsWordsSplitByWindowsLineWrapHyphens() {
    String document = "Die Studien-\r\nordnung gilt.";
    answer(findings(finding("\"OTHER\"", "\"Studienordnung gilt\"", "\"u\"")));

    assertThat(screening.evaluate(document).findings().getFirst().evidence())
        .isEqualTo("Studien-\r\nordnung gilt");
  }

  @Test
  void joinsWordsSplitByUnicodeLineWrapHyphens() {
    String document = "Die Anmel\u2010 \ndung gilt.";
    answer(findings(finding("\"OTHER\"", "\"Anmeldung gilt\"", "\"u\"")));

    assertThat(screening.evaluate(document).findings().getFirst().evidence())
        .isEqualTo("Anmel\u2010 \ndung gilt");
  }

  @Test
  void keepsAHyphenThatIsNotAtTheEndOfALine() {
    String document = "A well-known sender asks for the payment.";
    answer(findings(finding("\"OTHER\"", "\"well-known sender\"", "\"u\"")));

    assertThat(screening.evaluate(document).findings().getFirst().evidence()).isEqualTo("well-known sender");
  }

  @Test
  void countsPageSeparatorsBeforeTheEvidence() {
    String document = "One\f\fTwo\nThree payment account";
    answer(findings(finding("\"OTHER\"", "\"payment account\"", "\"u\"")));

    assertThat(screening.evaluate(document).findings().getFirst().location()).isEqualTo("Page 3, line 2");
  }

  @Test
  void returnsNoFindingsWhenTheModelFindsNothing() {
    answer("{\"findings\":[]}");

    assertThat(screening.evaluate(DOCUMENT).findings()).isEmpty();
  }
}

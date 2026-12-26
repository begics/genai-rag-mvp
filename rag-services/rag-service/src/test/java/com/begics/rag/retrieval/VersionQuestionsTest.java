package com.begics.rag.retrieval;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class VersionQuestionsTest {
  @ParameterizedTest
  @ValueSource(strings = {
      "What applied in 2025?", "Which rules were in force in 2025?",
      "Was galt 2025?", "Was galt im Jahr 2025?", "Welche Regeln galten 2025?",
      "Qu’est-ce qui s’appliquait en 2025 ?", "Qu'est-ce qui était en vigueur en 2025 ?",
      "Quelles règles s'appliquaient en 2025 ?",
      "Compare version 3 and version 4 of the remote work policy: how did the allowance change?",
      "What did version 3 say about laptops?", "What is new in v4?", "What changed in the remote work policy?",
      "What has changed since last year?", "How has the home-office allowance changed?",
      "What was the allowance under the previous policy?", "What did the old remote work policy say?",
      "Show the differences between the two versions",
      "Was hat sich in der Richtlinie geändert?", "Was wurde bei den Spesen geändert?",
      "Wie hoch war der Betrag in der alten Fassung?", "Vergleiche die beiden Versionen", "Was steht in Fassung 2?",
      "Wie hat sich die Entschädigung verändert?",
      "Qu'est-ce qui a changé dans le règlement ?", "Que disait l'ancienne version ?",
      "Quelle est la différence entre les deux versions ?", "Que disait la version précédente ?"})
  void looksAtReplacedVersions(String question) {
    assertThat(VersionQuestions.asksAcrossVersions(question)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "What applies now to employees hired in 2025?", "Who applied in 2025?",
      "Was gilt für Verträge aus dem Jahr 2025?", "Wer wurde 2025 eingestellt?",
      "Quelle règle s’applique aux contrats signés en 2025 ?", "Qui a postulé en 2025 ?",
      "What is the current monthly home-office allowance?",
      "Within how many days must equipment be returned after leaving, under the policy in force?",
      "How much is a private mobile used for work compensated per month now?",
      "Wie hoch ist die aktuelle monatliche Entschädigung für ein privates Mobiltelefon?",
      "How do I change my password?", "Who approves changes to the budget?", "Which version is current?",
      "What does the latest version say?", "Compare the two suppliers", "How old is the building?",
      "Wie ändere ich mein Passwort?", "Quel est le montant actuel ?", "How many days of holiday do I get?"})
  void staysWithCurrentVersions(String question) {
    assertThat(VersionQuestions.asksAcrossVersions(question)).isFalse();
  }

  @org.junit.jupiter.api.Test
  void aMissingQuestionIsNotAboutVersions() {
    assertThat(VersionQuestions.asksAcrossVersions(null)).isFalse();
  }
}

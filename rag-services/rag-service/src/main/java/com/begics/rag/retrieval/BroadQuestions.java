package com.begics.rag.retrieval;

import java.util.Locale;
import java.util.regex.Pattern;

/** Recognises questions that ask for an overview or a comparison, in English, German and French. */
public final class BroadQuestions {
  private static final Pattern BROAD = Pattern.compile(
      "\\b(summari[sz]e|summary|overview|compare|comparison|contrast|differences?|pros and cons|list all|all the"
          + "|zusammenfass\\w*|fass\\w*\\b.*\\bzusammen|überblick|übersicht|vergleich\\w*|unterschied\\w*|gegenüberstell\\w*"
          + "|résum\\w*|aperçu|compar\\w*|différences?|synthèse|vue d'ensemble)\\b",
      Pattern.UNICODE_CASE | Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS);

  private BroadQuestions() {}

  public static boolean isBroad(String question) {
    return question != null && BROAD.matcher(question.toLowerCase(Locale.ROOT)).find();
  }
}

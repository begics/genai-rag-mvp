package com.begics.rag.retrieval;

import java.util.regex.Pattern;

/**
 * Recognises questions about an earlier version or about what changed, in English, German and French. Search leaves
 * documents marked as replaced out, which is right for questions about the current rule and wrong for these.
 */
public final class VersionQuestions {
  private static final String OLD_EN = "(previous|earlier|older|old|former|prior|superseded|replaced|outdated|original)";
  private static final String TEXT_EN = "(versions?|editions?|revisions?|polic(y|ies)|rules?|guidelines?|regulations?|contracts?)";
  private static final String TEXT_DE =
      "(version(en)?|fassung(en)?|ausgaben?|revision(en)?|richtlinien?|regeln?|regelung(en)?|reglemente?s?|weisung(en)?"
          + "|vertr(a|ä)ge?)";
  private static final Pattern ACROSS_VERSIONS = Pattern.compile("\\b("
      // Require past applicability next to the year. A date alone can describe a current request.
      + "((what|which)(\\s+" + TEXT_EN + ")?\\s+(applied|(was|were)\\s+in\\s+force)\\s+in"
      + "|(was|welche[rns]?\\s+" + TEXT_DE + ")\\s+galt(en)?(\\s+im\\s+Jahr)?"
      + "|(qu['’]est-ce\\s+qui|quelles?\\s+(règles?|directives?|versions?|politiques?))"
      + "\\s+(s['’]appliquai(t|ent)|étai(t|ent)\\s+en\\s+vigueur)\\s+en)\\s+\\d{4}"
      // A named version: "version 3", "v4", "Fassung 2", "la version 3".
      + "|(versions?|revisions?|editions?|fassung(en)?|version(en)?)\\s+(nr\\.?\\s*|no\\.?\\s*)?\\d+|v\\d+(\\.\\d+)*"
      + "|" + OLD_EN + "\\s+(\\w+\\s+){0,3}" + TEXT_EN
      + "|(between|compare|both|all|different)\\s+(the\\s+)?(\\w+\\s+){0,3}(versions|editions|revisions)"
      + "|what('s|\\s+is|\\s+has|\\s+have)?\\s+(been\\s+)?(changed|different\\s+(from|since))|what\\s+changes\\b"
      + "|how\\s+(did|has|have)\\s+.{1,120}\\s+changed?"
      + "|(alte|ältere|frühere|vorherige|vorige|ehemalige|ersetzte|ursprüngliche)[nrsm]?\\s+(\\w+\\s+){0,3}" + TEXT_DE
      + "|(beiden?|allen?|zwischen\\s+den|vergleiche?)\\s+(\\w+\\s+){0,3}(versionen|fassungen)"
      + "|was\\s+(hat|haben)\\s+sich\\s+.{0,120}(geändert|verändert)|was\\s+(ist|wurde)\\s+.{0,120}geändert"
      + "|wie\\s+(hat|haben)\\s+sich\\s+.{1,120}(geändert|verändert)"
      + "|(ancienne|précédente|antérieure)s?\\s+(\\w+\\s+){0,2}(versions?|éditions?|règles?|directives?)"
      + "|(versions?|éditions?|règles?|directives?)\\s+(\\w+\\s+){0,3}(ancienne|précédente|antérieure)s?"
      + "|(deux|entre\\s+les|toutes\\s+les)\\s+(\\w+\\s+){0,2}versions"
      + "|qu(\\s*'|\\s*’)?est-ce\\s+qui\\s+a\\s+changé|qu(\\s*'|\\s*’)?est\\s+ce\\s+qui\\s+a\\s+changé"
      + "|comment\\s+.{1,120}\\s+(a|ont)(-\\w+)*\\s+changé"
      + ")\\b", Pattern.UNICODE_CASE | Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS);

  private VersionQuestions() {}

  public static boolean asksAcrossVersions(String question) {
    return question != null && ACROSS_VERSIONS.matcher(question).find();
  }
}

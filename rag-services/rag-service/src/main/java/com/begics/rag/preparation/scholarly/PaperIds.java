package com.begics.rag.preparation.scholarly;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Turns what a user typed into the canonical arXiv identifier or DOI that imports are keyed on. */
public final class PaperIds {
  // New style since April 2007: YYMM.NNNN, five digits from January 2015; optional version.
  private static final Pattern ARXIV_NEW = Pattern.compile("(\\d{2})(\\d{2})\\.(\\d{4,5})(v\\d{1,3})?");
  // Old style: archive[.SUBJECT]/YYMMNNN; optional version.
  private static final Pattern ARXIV_OLD =
      Pattern.compile("([a-z]+(?:-[a-z]+)?)(\\.[A-Z]{2})?/(\\d{2})(\\d{2})(\\d{3})(v\\d{1,3})?");
  private static final Pattern ARXIV_PREFIX = Pattern.compile(
      "^(?:arxiv:|https?://(?:www\\.|export\\.)?arxiv\\.org/(?:abs|pdf)/)", Pattern.CASE_INSENSITIVE);
  private static final Pattern DOI_PREFIX = Pattern.compile(
      "^(?:doi:|https?://(?:dx\\.)?doi\\.org/)", Pattern.CASE_INSENSITIVE);
  private static final Pattern DOI = Pattern.compile("10\\.\\d{4,9}/[\\x21-\\x7e]{1,280}");
  private static final Pattern ARXIV_DOI = Pattern.compile("10\\.48550/arxiv\\.(.+)");

  private PaperIds() {}

  /** An arXiv paper; {@code id} has no version, so every version of a paper is the same import. */
  public record ArxivId(String id, int year) {}

  public static ArxivId arxiv(String input) {
    String value = input == null ? "" : ARXIV_PREFIX.matcher(input.strip()).replaceFirst("");
    if (value.endsWith(".pdf")) {
      value = value.substring(0, value.length() - 4);
    }
    Matcher modern = ARXIV_NEW.matcher(value);
    if (modern.matches()) {
      int yy = Integer.parseInt(modern.group(1));
      int month = Integer.parseInt(modern.group(2));
      boolean fiveDigits = modern.group(3).length() == 5;
      // Four-digit numbers ran from 0704 to 1412, five-digit ones start at 1501.
      if (month >= 1 && month <= 12 && yy * 100 + month >= 704 && fiveDigits == (yy >= 15)) {
        return new ArxivId(modern.group(1) + modern.group(2) + "." + modern.group(3), 2000 + yy);
      }
    }
    Matcher legacy = ARXIV_OLD.matcher(value);
    if (legacy.matches()) {
      int yy = Integer.parseInt(legacy.group(3));
      int month = Integer.parseInt(legacy.group(4));
      int year = yy >= 91 ? 1900 + yy : 2000 + yy;
      if (month >= 1 && month <= 12 && year <= 2007) {
        String subject = legacy.group(2) == null ? "" : legacy.group(2);
        return new ArxivId(legacy.group(1) + subject + "/" + legacy.group(3) + legacy.group(4) + legacy.group(5),
            year);
      }
    }
    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
        "Enter an arXiv identifier such as 2401.01234 or hep-th/9901001");
  }

  /** A DOI in lower case without resolver prefix. */
  public static String doi(String input) {
    String value = input == null ? "" : DOI_PREFIX.matcher(input.strip()).replaceFirst("");
    if (!DOI.matcher(value).matches()) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a DOI such as 10.1038/nature12373");
    }
    return value.toLowerCase(Locale.ROOT);
  }

  /** arXiv registers a DOI for every paper; such a DOI is imported from arXiv, so it is not stored twice. */
  public static Optional<ArxivId> arxivFromDoi(String normalizedDoi) {
    Matcher matcher = ARXIV_DOI.matcher(normalizedDoi);
    if (!matcher.matches()) {
      return Optional.empty();
    }
    try {
      return Optional.of(arxiv(matcher.group(1)));
    } catch (ResponseStatusException notAnArxivId) {
      return Optional.empty();
    }
  }
}

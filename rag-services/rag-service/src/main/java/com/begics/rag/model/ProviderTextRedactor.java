package com.begics.rag.model;

import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ProviderTextRedactor {
  private static final Pattern EMAIL = Pattern.compile(
      "(?i)(?<![\\w.+-])[\\w.+-]+@[\\w.-]+\\.[a-z]{2,}(?![\\w-])");
  private static final Pattern PHONE = Pattern.compile(
      "(?<!\\w)(?:\\+\\d{1,3}[ .-]?)?(?:\\(?\\d{2,4}\\)?[ .-]){1,3}\\d{2,4}(?!\\w)");
  private static final Pattern ISO_DATE = Pattern.compile(
      "(?<!\\d)(?:19|20)\\d{2}-(?:0[1-9]|1[0-2])-(?:0[1-9]|[12]\\d|3[01])(?!\\d)");
  private static final Pattern CARD = Pattern.compile(
      "(?<!\\d)(?:\\d[ -]?){13,19}(?!\\d)");

  public String redact(String text) {
    if (text == null || text.isEmpty()) {
      return text;
    }
    String withoutCards = replaceCards(text);
    String redacted = replace(EMAIL, withoutCards, "[REDACTED_EMAIL]");
    return replacePhones(redacted);
  }

  /** Redacts text that arrives in pieces and passes each finished piece to {@code sink}. */
  public Incremental incremental(Consumer<String> sink) {
    return new Incremental(sink);
  }

  /**
   * Releases redacted text as soon as later text can no longer change it. Text is released up to
   * the last whitespace that no pattern above can span: a line break or tab always, and a space
   * unless a digit or ')' precedes it, because phone and card separators only follow those. The
   * released pieces therefore concatenate to exactly {@link #redact} of the whole text. Keep this
   * rule in step with the patterns; {@code ProviderTextRedactorTest} checks the equivalence.
   */
  public final class Incremental {
    private final Consumer<String> sink;
    private final StringBuilder pending = new StringBuilder();
    private final StringBuilder released = new StringBuilder();

    private Incremental(Consumer<String> sink) {
      this.sink = sink;
    }

    public void append(String text) {
      if (text == null || text.isEmpty()) {
        return;
      }
      pending.append(text);
      int cut = lastSafeCut(pending);
      if (cut > 0) {
        release(pending.substring(0, cut));
        pending.delete(0, cut);
      }
    }

    /** Releases what is still held back and returns everything released. */
    public String finish() {
      if (!pending.isEmpty()) {
        release(pending.toString());
        pending.setLength(0);
      }
      return released.toString();
    }

    private void release(String raw) {
      String redacted = redact(raw);
      released.append(redacted);
      if (!redacted.isEmpty()) {
        sink.accept(redacted);
      }
    }
  }

  private static int lastSafeCut(CharSequence text) {
    for (int i = text.length() - 1; i >= 0; i--) {
      char character = text.charAt(i);
      if (!Character.isWhitespace(character)) {
        continue;
      }
      // At index 0 the previous character was released at an earlier cut, so it is whitespace.
      if (character != ' ' || i == 0 || !precedesSeparator(text.charAt(i - 1))) {
        return i + 1;
      }
    }
    return 0;
  }

  private static boolean precedesSeparator(char character) {
    return (character >= '0' && character <= '9') || character == ')';
  }

  private static String replaceCards(String text) {
    Matcher cards = CARD.matcher(text);
    StringBuffer result = new StringBuffer();
    while (cards.find()) {
      String candidate = cards.group();
      cards.appendReplacement(result, Matcher.quoteReplacement(
          passesLuhn(candidate) ? "[REDACTED_PAYMENT_CARD]" : candidate));
    }
    cards.appendTail(result);
    return result.toString();
  }

  private static String replacePhones(String text) {
    Matcher phones = PHONE.matcher(text);
    StringBuffer result = new StringBuffer();
    while (phones.find()) {
      String candidate = phones.group();
      long digitCount = candidate.chars().filter(Character::isDigit).count();
      phones.appendReplacement(result, Matcher.quoteReplacement(
          !ISO_DATE.matcher(candidate).matches() && digitCount >= 7 && digitCount <= 15
              ? "[REDACTED_PHONE]" : candidate));
    }
    phones.appendTail(result);
    return result.toString();
  }

  private static String replace(Pattern pattern, String text, String replacement) {
    return pattern.matcher(text).replaceAll(Matcher.quoteReplacement(replacement));
  }

  private static boolean passesLuhn(String value) {
    int sum = 0;
    boolean doubleDigit = false;
    for (int i = value.length() - 1; i >= 0; i--) {
      char character = value.charAt(i);
      if (character == ' ' || character == '-') {
        continue;
      }
      int digit = character - '0';
      if (doubleDigit) {
        digit *= 2;
        if (digit > 9) {
          digit -= 9;
        }
      }
      sum += digit;
      doubleDigit = !doubleDigit;
    }
    return sum % 10 == 0;
  }
}

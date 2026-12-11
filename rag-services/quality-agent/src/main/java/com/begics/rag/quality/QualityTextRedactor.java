package com.begics.rag.quality;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class QualityTextRedactor {
  private static final Pattern EMAIL = Pattern.compile(
      "(?i)(?<![\\w.+-])[\\w.+-]+@[\\w.-]+\\.[a-z]{2,}(?![\\w-])");
  private static final Pattern PHONE = Pattern.compile(
      "(?<!\\w)(?:\\+\\d{1,3}[ .-]?)?(?:\\(?\\d{2,4}\\)?[ .-]){1,3}\\d{2,4}(?!\\w)");
  private static final Pattern ISO_DATE = Pattern.compile(
      "(?<!\\d)(?:19|20)\\d{2}-(?:0[1-9]|1[0-2])-(?:0[1-9]|[12]\\d|3[01])(?!\\d)");
  private static final Pattern CARD = Pattern.compile("(?<!\\d)(?:\\d[ -]?){13,19}(?!\\d)");

  String redact(String text) {
    if (text == null || text.isEmpty()) {
      return text;
    }
    Matcher cards = CARD.matcher(text);
    StringBuffer withoutCards = new StringBuffer();
    while (cards.find()) {
      cards.appendReplacement(withoutCards, Matcher.quoteReplacement(
          passesLuhn(cards.group()) ? "[REDACTED_PAYMENT_CARD]" : cards.group()));
    }
    cards.appendTail(withoutCards);
    String withoutEmail = EMAIL.matcher(withoutCards.toString()).replaceAll("[REDACTED_EMAIL]");
    Matcher phones = PHONE.matcher(withoutEmail);
    StringBuffer result = new StringBuffer();
    while (phones.find()) {
      String candidate = phones.group();
      long digitCount = candidate.chars().filter(Character::isDigit).count();
      boolean phone = !ISO_DATE.matcher(candidate).matches() && digitCount >= 7 && digitCount <= 15;
      phones.appendReplacement(result, Matcher.quoteReplacement(phone ? "[REDACTED_PHONE]" : candidate));
    }
    phones.appendTail(result);
    return result.toString();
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
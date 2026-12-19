package com.begics.rag.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/** Small helpers shared by the connectors. */
final class Connectors {
  private static final Pattern DOI = Pattern.compile("10\\.\\d{4,9}/[\\x21-\\x7e]{1,280}");
  private static final Pattern YEAR = Pattern.compile("(1[5-9]\\d\\d|2\\d\\d\\d)");

  private Connectors() {}

  /** The bare DOI in a value such as {@code https://doi.org/10.1/x} or {@code doi:10.1/x}; null if there is none. */
  static String doi(String value) {
    if (value == null) return null;
    Matcher matcher = DOI.matcher(value.strip());
    return matcher.find() ? matcher.group().replaceAll("[.,;]+$", "") : null;
  }

  static Integer year(String value) {
    if (value == null) return null;
    Matcher matcher = YEAR.matcher(value);
    return matcher.find() ? Integer.parseInt(matcher.group(1)) : null;
  }

  static Integer year(JsonNode node) {
    if (node == null || node.isNull() || node.isMissingNode()) return null;
    return node.isNumber() ? Integer.valueOf(node.intValue()) : year(node.asString());
  }

  static String text(JsonNode node) {
    if (node == null || node.isNull() || node.isMissingNode()) return "";
    if (node.isArray()) return node.isEmpty() ? "" : text(node.get(0));
    return node.asString();
  }

  static List<String> names(JsonNode array, String field) {
    List<String> names = new ArrayList<>();
    if (array == null || !array.isArray()) return names;
    for (JsonNode item : array) {
      String name = field == null ? item.asString() : text(item.path(field));
      if (!name.isBlank()) names.add(name);
    }
    return names;
  }

  /** The link if it is an https address, otherwise null. */
  static String https(String url) {
    if (url == null || url.isBlank()) return null;
    try {
      URI uri = URI.create(url.strip());
      return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null
          ? uri.toString() : null;
    } catch (IllegalArgumentException invalid) {
      return null;
    }
  }

  static String firstHttps(String... urls) {
    for (String url : urls) {
      String safe = https(url);
      if (safe != null) return safe;
    }
    return null;
  }

  static String lower(String value) {
    return value.toLowerCase(Locale.ROOT);
  }
}

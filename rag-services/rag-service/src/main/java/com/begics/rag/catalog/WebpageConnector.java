package com.begics.rag.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the one https page the user named and lists its https links whose text or address contains every topic
 * word (or all links when there is no topic), PDFs first. Link only; nothing else on that site is fetched.
 */
final class WebpageConnector implements CatalogConnector {
  private static final Pattern LINK = Pattern.compile("(?is)<a\\b[^>]*?href\\s*=\\s*([\"'])(.*?)\\1[^>]*>(.*?)</a>");
  private static final Pattern TITLE = Pattern.compile("(?is)<title[^>]*>(.*?)</title>");

  private final CatalogHttp http;

  WebpageConnector(CatalogHttp http) {
    this.http = http;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.WEBPAGE;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    if (query.siteUrl() == null || query.page() > 1) return List.of();
    String html = http.html(query.siteUrl());
    Matcher titleMatch = TITLE.matcher(html);
    String pageTitle = titleMatch.find() ? CatalogEntry.text(titleMatch.group(1), 200) : query.siteUrl().getHost();
    List<String> terms = query.terms();
    Map<String, String> links = new LinkedHashMap<>();
    Matcher matcher = LINK.matcher(html);
    while (matcher.find() && links.size() < 500) {
      String target = resolve(query.siteUrl(), matcher.group(2).replace("&amp;", "&"));
      if (target == null) continue;
      String text = CatalogEntry.text(matcher.group(3), 300);
      String haystack = (text + " " + target).toLowerCase(Locale.ROOT);
      if (terms.stream().allMatch(haystack::contains)) links.putIfAbsent(target, text.isBlank() ? target : text);
    }
    List<CatalogEntry> pdfs = new ArrayList<>();
    List<CatalogEntry> pages = new ArrayList<>();
    for (Map.Entry<String, String> link : links.entrySet()) {
      boolean pdf = link.getKey().toLowerCase(Locale.ROOT).matches(".*\\.pdf([?#].*)?");
      CatalogEntry entry = CatalogEntry.of(CatalogSource.WEBPAGE, link.getKey(), link.getValue() + (pdf ? " [PDF]" : ""),
          List.of(), null, "Linked from " + pageTitle, link.getKey(), CatalogEntry.ImportKind.NONE, null);
      (pdf ? pdfs : pages).add(entry);
    }
    pdfs.addAll(pages);
    return pdfs.stream().limit(query.limit()).toList();
  }

  private static String resolve(URI page, String href) {
    if (href.isBlank() || href.startsWith("#") || href.toLowerCase(Locale.ROOT).startsWith("javascript:")) return null;
    try {
      URI target = page.resolve(href.strip());
      return Connectors.https(target.toString());
    } catch (IllegalArgumentException invalid) {
      return null;
    }
  }
}

package com.begics.rag.catalog;

import com.begics.rag.preparation.scholarly.SafeXml;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * swisscovery, the catalog of the Swiss academic libraries (SLSP), through its public SRU interface in MARCXML. Only
 * metadata; results link to the record in swisscovery, newest first (the SRU interface has no relevance order; its
 * default is by title). Search words are reduced to letters, digits and spaces so they cannot alter the CQL query.
 */
final class SwisscoveryConnector implements CatalogConnector {
  private static final String MARC = "http://www.loc.gov/MARC21/slim";
  private static final Pattern MMS_ID = Pattern.compile("99[0-9]{6,20}");
  private static final Pattern YEAR = Pattern.compile("(1[5-9][0-9]{2}|2[0-9]{3})");
  private final CatalogHttp http;
  private final URI base;

  SwisscoveryConnector(CatalogHttp http, URI base) {
    this.http = http;
    this.base = base;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.SWISSCOVERY;
  }

  static String words(String text) {
    return text.replaceAll("[^\\p{L}\\p{N} ]", " ").strip().replaceAll("\\s+", " ");
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    String words = words(query.combined());
    if (words.isEmpty()) return List.of();
    URI uri = URI.create(base + "?version=1.2&operation=searchRetrieve&recordSchema=marcxml&maximumRecords="
        + query.limit() + "&startRecord=" + (query.offset() + 1)
        + "&query=" + CatalogHttp.encode("alma.all_for_ui=\"" + words + "\" sortBy alma.main_pub_date/sort.descending"));
    Document document;
    try {
      document = SafeXml.parse(http.xml(uri));
    } catch (IllegalArgumentException unreadable) {
      throw new CatalogHttp.CatalogUnavailableException("sent an answer that could not be read");
    }
    List<CatalogEntry> entries = new ArrayList<>();
    NodeList records = document.getElementsByTagNameNS(MARC, "record");
    for (int i = 0; i < records.getLength() && entries.size() < query.limit(); i++) {
      Element record = (Element) records.item(i);
      String id = control(record, "001");
      String title = title(record);
      if (title.isBlank() || !MMS_ID.matcher(id).matches()) continue;
      List<String> authors = new ArrayList<>();
      for (String tag : List.of("100", "110", "700", "710")) {
        for (String name : subfields(record, tag, "a")) {
          String cleaned = trimPunctuation(name);
          if (!cleaned.isBlank() && !authors.contains(cleaned)) authors.add(cleaned);
        }
      }
      String publisher = trimPunctuation(String.join(" ", subfields(record, "264", "b")));
      if (publisher.isBlank()) publisher = trimPunctuation(String.join(" ", subfields(record, "260", "b")));
      entries.add(CatalogEntry.of(CatalogSource.SWISSCOVERY, id, title, authors, year(record), publisher,
          "https://swisscovery.slsp.ch/discovery/fulldisplay?docid=alma" + id + "&vid=41SLSP_NETWORK:VU1_UNION",
          CatalogEntry.ImportKind.NONE, null));
    }
    return entries;
  }

  /** Title proper and remainder (245 $a $b), without the cataloguing punctuation. */
  private static String title(Element record) {
    String main = String.join(" ", subfields(record, "245", "a"));
    String rest = String.join(" ", subfields(record, "245", "b"));
    String title = trimPunctuation(main) + (rest.isBlank() ? "" : ": " + trimPunctuation(rest));
    return title.strip();
  }

  /** The year of publication (264/260 $c), else the date in the fixed field 008. */
  private static Integer year(Element record) {
    for (String tag : List.of("264", "260")) {
      for (String date : subfields(record, tag, "c")) {
        Matcher matcher = YEAR.matcher(date);
        if (matcher.find()) return Integer.parseInt(matcher.group(1));
      }
    }
    String fixed = control(record, "008");
    if (fixed.length() >= 11) {
      Matcher matcher = YEAR.matcher(fixed.substring(7, 11));
      if (matcher.matches()) return Integer.parseInt(matcher.group(1));
    }
    return null;
  }

  private static String control(Element record, String tag) {
    NodeList fields = record.getElementsByTagNameNS(MARC, "controlfield");
    for (int i = 0; i < fields.getLength(); i++) {
      Element field = (Element) fields.item(i);
      if (tag.equals(field.getAttribute("tag"))) return field.getTextContent().strip();
    }
    return "";
  }

  private static List<String> subfields(Element record, String tag, String code) {
    List<String> values = new ArrayList<>();
    NodeList fields = record.getElementsByTagNameNS(MARC, "datafield");
    for (int i = 0; i < fields.getLength(); i++) {
      Element field = (Element) fields.item(i);
      if (!tag.equals(field.getAttribute("tag"))) continue;
      NodeList subfields = field.getElementsByTagNameNS(MARC, "subfield");
      for (int j = 0; j < subfields.getLength(); j++) {
        Element subfield = (Element) subfields.item(j);
        if (code.equals(subfield.getAttribute("code"))) values.add(subfield.getTextContent().strip());
      }
    }
    return values;
  }

  private static String trimPunctuation(String value) {
    // MARC marks the words a title is not filed under ("<<The>> information retrieval series"): keep them, unmarked.
    return value.replace("<<", "").replace(">>", "").strip()
        .replaceAll("[\\s/:;,=]+$", "").replaceAll("(?<![A-Z])\\.$", "").strip();
  }
}

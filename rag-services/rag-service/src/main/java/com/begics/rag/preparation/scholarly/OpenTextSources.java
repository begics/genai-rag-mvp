package com.begics.rag.preparation.scholarly;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Texts that catalogs offer under a public-domain or open licence: Project Gutenberg books, Internet Archive texts,
 * ClinicalTrials.gov studies, openFDA drug labels, EUR-Lex acts and Fedlex Swiss federal acts. Each is fetched again
 * by its identifier from the source's own API (never from a link a client sent), checked against the source's licence
 * rule and returned as a text, Markdown or HTML file for the ordinary upload, screening and review path.
 */
public class OpenTextSources {
  static final long MAX_METADATA_BYTES = 2L * 1024 * 1024;
  static final long MAX_TEXT_BYTES = 20L * 1024 * 1024;
  /** Share of word-like tokens an OCR text needs; below it the scan is too poor to be worth indexing. */
  static final double MIN_OCR_WORD_SHARE = 0.6;
  private static final Pattern GUTENBERG_START = Pattern.compile("(?m)^\\*\\*\\* ?START OF (THE|THIS) PROJECT GUTENBERG.*$");
  private static final Pattern GUTENBERG_END = Pattern.compile("(?m)^\\*\\*\\* ?END OF (THE|THIS) PROJECT GUTENBERG.*$");
  private static final Pattern WORD = Pattern.compile("[\\p{L}]{2,}[\\p{L}'’-]*[.,;:!?\"')\\]]*");

  /** The catalogs a text can be imported from; the names match the catalog search's sources. */
  public enum Source {
    GUTENBERG("\\d{1,7}"),
    INTERNET_ARCHIVE("[A-Za-z0-9][A-Za-z0-9._-]{0,99}"),
    CLINICAL_TRIALS("NCT\\d{8}"),
    OPENFDA("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"),
    EUR_LEX("[0-9A-Za-z()./_-]{3,60}"),
    FEDLEX("\\d{1,3}(?:\\.\\d{1,4}){0,4}");

    private final Pattern id;

    Source(String id) {
      this.id = Pattern.compile(id);
    }

    public static Source of(String name) {
      try {
        return valueOf(String.valueOf(name).strip().toUpperCase(Locale.ROOT));
      } catch (IllegalArgumentException unknown) {
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "This catalog does not offer texts to import");
      }
    }

    public String checkedId(String value) {
      String id = value == null ? "" : value.strip();
      if (!this.id.matcher(id).matches()) {
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "This is not a valid identifier for the catalog");
      }
      return id;
    }
  }

  /** A text ready to upload, with where it came from; {@code extension} is txt, md or html. */
  public record OpenText(String title, String authors, Integer year, String license, String url, String extension,
                         byte[] content) {}

  /** The sources' API addresses; tests point them at a local server. */
  public record Endpoints(URI gutendex, String gutenbergSite, URI archive, URI clinicalTrials, URI openFda,
                          URI eurLex, URI fedlexSparql, String fedlexSite) {
    public static Endpoints production() {
      return new Endpoints(URI.create("https://gutendex.com/books/"), "gutenberg.org", URI.create("https://archive.org/"),
          URI.create("https://clinicaltrials.gov/api/v2/studies/"), URI.create("https://api.fda.gov/drug/label.json"),
          URI.create("https://eur-lex.europa.eu/legal-content/EN/TXT/HTML/"),
          URI.create("https://fedlex.data.admin.ch/sparqlendpoint"), "fedlex.admin.ch");
    }
  }

  private final SafeHttpFetcher fetcher;
  private final ObjectMapper json;
  private final Endpoints endpoints;

  public OpenTextSources(SafeHttpFetcher fetcher, ObjectMapper json, Endpoints endpoints) {
    this.fetcher = fetcher;
    this.json = json;
    this.endpoints = endpoints;
  }

  public OpenText fetch(Source source, String id) {
    return switch (source) {
      case GUTENBERG -> gutenberg(id);
      case INTERNET_ARCHIVE -> internetArchive(id);
      case CLINICAL_TRIALS -> clinicalTrial(id);
      case OPENFDA -> drugLabel(id);
      case EUR_LEX -> eurLex(id);
      case FEDLEX -> fedlex(id);
    };
  }

  private OpenText gutenberg(String id) {
    JsonNode book = metadata(endpoints.gutendex().resolve(id + "/"));
    if (!book.path("copyright").isBoolean() || book.path("copyright").booleanValue()) {
      throw refused("Project Gutenberg does not list this book as free of copyright in the United States");
    }
    String textUrl = null;
    for (var format : book.path("formats").properties()) {
      if (format.getKey().startsWith("text/plain") && format.getValue().isString()) {
        textUrl = format.getValue().stringValue();
        if (format.getKey().contains("utf-8")) break;
      }
    }
    // Gutendex names the text's address; only an address on Project Gutenberg's own site is followed.
    URI text = onSite(textUrl, endpoints.gutenbergSite());
    if (text == null) throw notFound("This book has no plain-text edition");
    String body = gutenbergBody(utf8(download(text, "text/plain")));
    return new OpenText(book.path("title").asString(""), names(book.path("authors")), null,
        "public-domain-us (Project Gutenberg)", "https://www.gutenberg.org/ebooks/" + id, "txt",
        body.getBytes(StandardCharsets.UTF_8));
  }

  /** The book between Project Gutenberg's start and end lines, without the licence header and footer. */
  static String gutenbergBody(String text) {
    Matcher start = GUTENBERG_START.matcher(text);
    int from = start.find() ? start.end() : 0;
    Matcher end = GUTENBERG_END.matcher(text);
    int to = end.find(from) ? end.start() : text.length();
    String body = text.substring(from, to).strip();
    if (body.isEmpty()) throw unreadable("The book has no readable text");
    return body + "\n";
  }

  private OpenText internetArchive(String id) {
    JsonNode item = metadata(endpoints.archive().resolve("metadata/" + id));
    JsonNode about = item.path("metadata");
    String licence = about.path("licenseurl").asString("");
    String status = about.path("possible-copyright-status").asString("");
    boolean open = licence.matches("https?://creativecommons\\.org/(licenses|publicdomain)/.*")
        || status.toUpperCase(Locale.ROOT).contains("NOT_IN_COPYRIGHT");
    if (!open) throw refused("The Internet Archive lists no public-domain status or Creative Commons licence for it");
    String textFile = null;
    for (JsonNode file : item.path("files")) {
      String name = file.path("name").asString("");
      // A name without slashes stays inside the item once encoded into the download path.
      if (name.endsWith("_djvu.txt") && name.length() <= 200 && !name.contains("/")
          && name.chars().noneMatch(Character::isISOControl)) {
        textFile = name;
        break;
      }
    }
    if (textFile == null) throw notFound("This item has no text edition");
    URI text = endpoints.archive().resolve("download/" + id + "/" + URLEncoder.encode(textFile, StandardCharsets.UTF_8)
        .replace("+", "%20"));
    String body = utf8(download(text, "text/plain"));
    if (!readableOcr(body)) throw unreadable("The scanned text is too poor to index");
    return new OpenText(about.path("title").asString(""), joined(about.path("creator")),
        year(about.path("date").asString("")), licence.isBlank() ? "public-domain (Internet Archive)" : licence,
        "https://archive.org/details/" + id, "txt", (body.strip() + "\n").getBytes(StandardCharsets.UTF_8));
  }

  /** Whether at least {@link #MIN_OCR_WORD_SHARE} of the tokens look like words and there is enough of them. */
  static boolean readableOcr(String text) {
    String[] tokens = text.strip().split("\\s+");
    if (tokens.length < 50) return false;
    long words = java.util.Arrays.stream(tokens).filter(token -> WORD.matcher(token).matches()).count();
    return words >= MIN_OCR_WORD_SHARE * tokens.length;
  }

  private OpenText clinicalTrial(String id) {
    JsonNode protocol = metadata(endpoints.clinicalTrials().resolve(id + "?format=json")).path("protocolSection");
    String title = protocol.path("identificationModule").path("briefTitle").asString("");
    if (title.isBlank()) throw notFound("ClinicalTrials.gov has no study with this number");
    StringBuilder md = new StringBuilder("# ").append(oneLine(title)).append("\n\n");
    field(md, "Official title", protocol.path("identificationModule").path("officialTitle").asString(""));
    field(md, "Study number", id);
    field(md, "Status", protocol.path("statusModule").path("overallStatus").asString(""));
    field(md, "Start", protocol.path("statusModule").path("startDateStruct").path("date").asString(""));
    field(md, "Sponsor", protocol.path("sponsorCollaboratorsModule").path("leadSponsor").path("name").asString(""));
    field(md, "Conditions", joined(protocol.path("conditionsModule").path("conditions")));
    List<String> interventions = new ArrayList<>();
    for (JsonNode intervention : protocol.path("armsInterventionsModule").path("interventions")) {
      interventions.add(intervention.path("name").asString("") + " (" + intervention.path("type").asString("") + ")");
    }
    field(md, "Interventions", String.join("; ", interventions));
    section(md, "Summary", protocol.path("descriptionModule").path("briefSummary").asString(""));
    section(md, "Detailed description", protocol.path("descriptionModule").path("detailedDescription").asString(""));
    section(md, "Eligibility", protocol.path("eligibilityModule").path("eligibilityCriteria").asString(""));
    StringBuilder outcomes = new StringBuilder();
    for (JsonNode outcome : protocol.path("outcomesModule").path("primaryOutcomes")) {
      outcomes.append("- ").append(oneLine(outcome.path("measure").asString(""))).append('\n');
    }
    section(md, "Primary outcomes", outcomes.toString());
    return new OpenText(title, protocol.path("sponsorCollaboratorsModule").path("leadSponsor").path("name").asString(""),
        year(protocol.path("statusModule").path("startDateStruct").path("date").asString("")),
        "public-domain (ClinicalTrials.gov, U.S. National Library of Medicine)",
        "https://clinicaltrials.gov/study/" + id, "md", md.toString().getBytes(StandardCharsets.UTF_8));
  }

  private static final Map<String, String> LABEL_SECTIONS = linked(
      "boxed_warning", "Boxed warning", "indications_and_usage", "Indications and usage",
      "dosage_and_administration", "Dosage and administration", "dosage_forms_and_strengths", "Dosage forms and strengths",
      "contraindications", "Contraindications", "warnings_and_cautions", "Warnings and precautions",
      "warnings", "Warnings", "adverse_reactions", "Adverse reactions", "drug_interactions", "Drug interactions",
      "use_in_specific_populations", "Use in specific populations", "overdosage", "Overdosage",
      "description", "Description", "clinical_pharmacology", "Clinical pharmacology",
      "active_ingredient", "Active ingredient", "purpose", "Purpose", "do_not_use", "Do not use",
      "stop_use", "Stop use", "storage_and_handling", "Storage and handling");

  private OpenText drugLabel(String id) {
    URI uri = URI.create(endpoints.openFda() + "?search=" + URLEncoder.encode("set_id:\"" + id + "\"",
        StandardCharsets.UTF_8) + "&limit=1");
    JsonNode label = metadata(uri).path("results").path(0);
    if (label.isMissingNode()) throw notFound("openFDA has no label with this set id");
    JsonNode names = label.path("openfda");
    String brand = names.path("brand_name").path(0).asString("");
    String generic = names.path("generic_name").path(0).asString("");
    String title = brand.isBlank() ? generic : generic.isBlank() ? brand : brand + " (" + generic + ")";
    StringBuilder md = new StringBuilder("# ").append(oneLine(title.isBlank() ? "Drug label " + id : title))
        .append("\n\n");
    field(md, "Manufacturer", joined(names.path("manufacturer_name")));
    field(md, "Route", joined(names.path("route")));
    field(md, "Label set id", id);
    field(md, "Effective", label.path("effective_time").asString(""));
    LABEL_SECTIONS.forEach((key, heading) -> section(md, heading, joined(label.path(key))));
    return new OpenText(title, joined(names.path("manufacturer_name")), year(label.path("effective_time").asString("")),
        "cc0 (openFDA, U.S. Food and Drug Administration)",
        "https://dailymed.nlm.nih.gov/dailymed/lookup.cfm?setid=" + id, "md", md.toString().getBytes(StandardCharsets.UTF_8));
  }

  private OpenText eurLex(String celex) {
    URI uri = URI.create(endpoints.eurLex() + "?uri=CELEX:" + URLEncoder.encode(celex, StandardCharsets.UTF_8));
    String html = utf8(download(uri, "text/html, application/xhtml+xml"));
    if (!html.substring(0, Math.min(html.length(), 4_000)).toLowerCase(Locale.ROOT).contains("<html")) {
      throw unreadable("EUR-Lex did not return the act's text");
    }
    return new OpenText(actTitle(html, celex), "", year(celex), "eu-reuse (Commission Decision 2011/833/EU)",
        "https://eur-lex.europa.eu/legal-content/EN/TXT/?uri=CELEX:" + URLEncoder.encode(celex, StandardCharsets.UTF_8),
        "html", html.getBytes(StandardCharsets.UTF_8));
  }

  /**
   * Fedlex query for the German HTML of the act filed under an SR number. An SR number can hold both the act in force
   * and a repealed predecessor (235.1: the revDSG and the 1992 DSG), so the act in force comes first. Its text lives on
   * dated versions ({@code jolux:isMemberOf} the act); the newest one already applicable on {@code today} is used.
   * The SR number is a typed literal in Fedlex, and the caller has checked it against {@link Source#FEDLEX}.
   */
  static String fedlexQuery(String sr, java.time.LocalDate today) {
    String german = "<http://publications.europa.eu/resource/authority/language/DEU>";
    return "PREFIX jolux: <http://data.legilux.public.lu/resource/ontology/jolux#> "
        + "PREFIX skos: <http://www.w3.org/2004/02/skos/core#> "
        + "SELECT ?work ?title ?date ?fileUrl WHERE { "
        + "?work jolux:classifiedByTaxonomyEntry/skos:notation \"" + sr + "\""
        + "^^<https://fedlex.data.admin.ch/vocabulary/notation-type/id-systematique> . "
        + "?work a jolux:ConsolidationAbstract ; jolux:inForceStatus ?status ; jolux:isRealizedBy ?workExpr . "
        + "?workExpr jolux:language " + german + " ; jolux:title ?title . "
        + "OPTIONAL { ?work jolux:dateDocument ?date } "
        + "?version jolux:isMemberOf ?work ; jolux:dateApplicability ?applicable ; jolux:isRealizedBy ?expr . "
        + "FILTER(?applicable <= \"" + today + "\"^^<http://www.w3.org/2001/XMLSchema#date>) "
        + "?expr jolux:language " + german + " ; jolux:isEmbodiedBy ?man . "
        + "?man jolux:format <http://publications.europa.eu/resource/authority/file-type/HTML> ; "
        + "jolux:isExemplifiedBy ?fileUrl . "
        + "} ORDER BY DESC(?status = <https://fedlex.data.admin.ch/vocabulary/enforcement-status/0>) "
        + "DESC(?applicable) LIMIT 1";
  }

  private OpenText fedlex(String sr) {
    String sparql = fedlexQuery(sr, java.time.LocalDate.now(java.time.ZoneId.of("Europe/Zurich")));
    URI queryUri = URI.create(endpoints.fedlexSparql() + "?query=" + URLEncoder.encode(sparql, StandardCharsets.UTF_8));
    JsonNode row = sparqlMetadata(queryUri).path("results").path("bindings").path(0);
    if (row.isMissingNode()) throw notFound("Fedlex has no consolidated HTML act with this SR number");
    // Only follow a document URL hosted on Fedlex's own site (or the loopback test server).
    URI fileUri = onFedlexSite(row.path("fileUrl").path("value").asString(""));
    if (fileUri == null) throw notFound("This Fedlex act has no HTML edition on Fedlex");
    String html = utf8(download(fileUri, "text/html, application/xhtml+xml"));
    if (!html.substring(0, Math.min(html.length(), 4_000)).toLowerCase(Locale.ROOT).contains("<html")) {
      throw unreadable("Fedlex did not return the act's text");
    }
    String title = oneLine(row.path("title").path("value").asString(""));
    if (title.isEmpty()) title = "Swiss federal act SR " + sr;
    String date = row.path("date").path("value").asString("");
    URI workUri = onFedlexSite(row.path("work").path("value").asString(""));
    String pageUrl = workUri != null ? workUri.toString()
        : "https://www.fedlex.admin.ch/de/search?sr=" + URLEncoder.encode(sr, StandardCharsets.UTF_8);
    return new OpenText(title, "Swiss Confederation (Fedlex)", year(date), "free-of-copyright (Art. 5 URG, Fedlex)",
        pageUrl, "html", html.getBytes(StandardCharsets.UTF_8));
  }

  private URI onFedlexSite(String url) {
    URI direct = onSite(url, endpoints.fedlexSite());
    if (direct != null) return direct;
    return "fedlex.admin.ch".equalsIgnoreCase(endpoints.fedlexSite()) ? onSite(url, "fedlex.data.admin.ch") : null;
  }

  private JsonNode sparqlMetadata(URI uri) {
    try {
      return json.readTree(download(uri, "application/sparql-results+json", MAX_METADATA_BYTES));
    } catch (JacksonException invalid) {
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The catalog sent an unreadable answer", invalid);
    }
  }

  /** The act's title paragraphs ({@code doc-ti}); the page title is only a file name. */
  static String actTitle(String html, String celex) {
    Matcher paragraph = Pattern.compile("(?is)<p[^>]*class=\"(?:oj-)?doc-ti\"[^>]*>(.*?)</p>").matcher(html);
    List<String> parts = new ArrayList<>();
    while (parts.size() < 3 && paragraph.find()) {
      String text = oneLine(paragraph.group(1).replaceAll("<[^>]*>", " ").replace("&nbsp;", " ").replace("&amp;", "&"));
      if (!text.isEmpty()) parts.add(text);
    }
    String title = String.join(" ", parts);
    if (title.isEmpty()) return "EU act CELEX " + celex;
    return title.length() <= 300 ? title : title.substring(0, 300).strip() + "…";
  }

  private JsonNode metadata(URI uri) {
    try {
      return json.readTree(download(uri, "application/json", MAX_METADATA_BYTES));
    } catch (JacksonException invalid) {
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The catalog sent an unreadable answer", invalid);
    }
  }

  private byte[] download(URI uri, String accept) {
    return download(uri, accept, MAX_TEXT_BYTES);
  }

  private byte[] download(URI uri, String accept, long maxBytes) {
    var body = new ByteArrayOutputStream();
    var response = fetcher.get(uri, accept, maxBytes, body);
    if (response.status() == 404 || response.status() == 410) throw notFound("The catalog has no such item");
    if (response.status() == 429 || response.status() == 503) {
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The catalog is busy. Try again in a minute.");
    }
    if (response.status() != 200) {
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
          "The catalog could not be read (status " + response.status() + ")");
    }
    return body.toByteArray();
  }

  static String utf8(byte[] bytes) {
    try {
      String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
      return text.startsWith("﻿") ? text.substring(1) : text;
    } catch (CharacterCodingException notUtf8) {
      throw unreadable("The text is not in UTF-8");
    }
  }

  /** The address if it is on the given site (or a subdomain of it), or null. The fetcher enforces https. */
  static URI onSite(String url, String site) {
    if (url == null) return null;
    try {
      URI uri = URI.create(url.strip());
      String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
      return uri.getUserInfo() == null && (host.equals(site) || host.endsWith("." + site)) ? uri : null;
    } catch (IllegalArgumentException invalid) {
      return null;
    }
  }

  private static String names(JsonNode authors) {
    List<String> names = new ArrayList<>();
    for (JsonNode author : authors) {
      String name = author.path("name").asString("");
      if (!name.isBlank()) names.add(name);
    }
    return String.join("; ", names);
  }

  private static String joined(JsonNode value) {
    if (value.isArray()) {
      List<String> parts = new ArrayList<>();
      value.forEach(part -> {
        if (!part.asString("").isBlank()) parts.add(part.asString("").strip());
      });
      return String.join("; ", parts);
    }
    return value.asString("");
  }

  private static Integer year(String value) {
    Matcher matcher = Pattern.compile("(1[5-9]\\d\\d|20\\d\\d)").matcher(value);
    return matcher.find() ? Integer.parseInt(matcher.group(1)) : null;
  }

  private static String oneLine(String value) {
    return value.replaceAll("\\s+", " ").strip();
  }

  private static void field(StringBuilder md, String name, String value) {
    if (!value.isBlank()) md.append("**").append(name).append(":** ").append(oneLine(value)).append("\n\n");
  }

  private static void section(StringBuilder md, String heading, String text) {
    if (!text.isBlank()) md.append("## ").append(heading).append("\n\n").append(text.strip()).append("\n\n");
  }

  private static Map<String, String> linked(String... pairs) {
    Map<String, String> map = new java.util.LinkedHashMap<>();
    for (int i = 0; i < pairs.length; i += 2) map.put(pairs[i], pairs[i + 1]);
    return map;
  }

  private static ResponseStatusException refused(String reason) {
    return new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Not imported: " + reason + ".");
  }

  private static ResponseStatusException notFound(String reason) {
    return new ResponseStatusException(HttpStatus.NOT_FOUND, reason + ".");
  }

  private static ResponseStatusException unreadable(String reason) {
    return new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, reason + ".");
  }
}

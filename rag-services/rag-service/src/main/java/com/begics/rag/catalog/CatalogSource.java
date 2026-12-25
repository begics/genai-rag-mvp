package com.begics.rag.catalog;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** The public catalogs a search can ask, with the group each belongs to. */
public enum CatalogSource {
  ARXIV("arXiv", Group.SCIENTIFIC, true),
  OPENALEX("OpenAlex", Group.SCIENTIFIC, false),
  CROSSREF("Crossref", Group.SCIENTIFIC, false),
  DOAJ("DOAJ", Group.SCIENTIFIC, true),
  EUROPE_PMC("Europe PMC", Group.SCIENTIFIC, false),
  SEMANTIC_SCHOLAR("Semantic Scholar", Group.SCIENTIFIC, false),
  HUGGING_FACE("Hugging Face Papers", Group.SCIENTIFIC, true),
  ZENODO("Zenodo", Group.SCIENTIFIC, false),
  OPENREVIEW("OpenReview", Group.SCIENTIFIC, false),
  HF_DATASETS("Hugging Face datasets", Group.SCIENTIFIC, false),
  OPENALEX_THESES("OpenAlex theses", Group.THESES, false),
  HAL_THESES("HAL theses", Group.THESES, false),
  GUTENBERG("Project Gutenberg", Group.BOOKS, true),
  INTERNET_ARCHIVE("Internet Archive", Group.BOOKS, true),
  OPEN_LIBRARY("Open Library", Group.BOOKS, false),
  LIBRIVOX("LibriVox", Group.BOOKS, false),
  WIKIPEDIA("Wikipedia", Group.BOOKS, true),
  WIKISOURCE("Wikisource", Group.BOOKS, true),
  WIKIDATA("Wikidata", Group.BOOKS, false),
  SWISSCOVERY("swisscovery", Group.BOOKS, false),
  GITHUB("GitHub", Group.CODE, true),
  STACK_OVERFLOW("Stack Overflow", Group.CODE, true),
  MAVEN_CENTRAL("Maven Central", Group.CODE, false),
  HACKER_NEWS("Hacker News", Group.CODE, false),
  EUR_LEX("EUR-Lex", Group.LEGAL, true),
  FEDLEX("Fedlex", Group.LEGAL, true),
  COURTLISTENER("CourtListener", Group.LEGAL, false),
  CLINICAL_TRIALS("ClinicalTrials.gov", Group.BIOMED, true),
  OPENFDA("openFDA drug labels", Group.BIOMED, true),
  SEC_EDGAR("SEC EDGAR", Group.FINANCE, true),
  NVD("NIST NVD", Group.SECURITY, false),
  WEBPAGE("Webpage", Group.WEBPAGE, true);

  /** A choice in the search form: several sources at once. */
  public enum Group { SCIENTIFIC, THESES, BOOKS, CODE, LEGAL, BIOMED, FINANCE, SECURITY, WEBPAGE }

  private final String label;
  private final Group group;
  private final boolean fullText;

  CatalogSource(String label, Group group, boolean fullText) {
    this.label = label;
    this.group = group;
    this.fullText = fullText;
  }

  public String label() {
    return label;
  }

  public Group group() {
    return group;
  }

  /** The source itself holds readable full text (not only metadata). */
  public boolean fullText() {
    return fullText;
  }

  /**
   * The sources for a form choice: a group name ({@code scientific}, {@code theses}, {@code books}, {@code code},
   * {@code legal}, {@code biomed}, {@code finance}, {@code security}, {@code webpage}), {@code all} (every source but
   * the webpage, which needs a page address), {@code rag_ir} (the sources for retrieval and RAG research, across groups),
   * one source name, or several source names separated by commas. {@code auto} is resolved by {@link CatalogRoute}.
   */
  public static List<CatalogSource> forChoice(String choice) {
    String value = choice == null || choice.isBlank() ? "SCIENTIFIC" : choice.strip().toUpperCase(Locale.ROOT);
    if ("ALL".equals(value)) {
      return Arrays.stream(values()).filter(source -> source != WEBPAGE).toList();
    }
    if ("RAG_IR".equals(value)) {
      return RAG_IR;
    }
    for (Group group : Group.values()) {
      if (group.name().equals(value)) {
        return Arrays.stream(values()).filter(source -> source.group == group).toList();
      }
    }
    return Arrays.stream(value.split(",", -1)).map(name -> named(name.strip())).distinct().toList();
  }

  private static CatalogSource named(String name) {
    for (CatalogSource source : values()) {
      if (source.name().equals(name)) return source;
    }
    throw new IllegalArgumentException("Unknown catalog choice");
  }

  static final Set<CatalogSource> PAGED_ONCE = Set.of(OPEN_LIBRARY, LIBRIVOX, HUGGING_FACE, WEBPAGE, CLINICAL_TRIALS,
      HF_DATASETS);

  /** Retrieval and RAG research: papers, reviewed submissions, datasets and code. */
  static final List<CatalogSource> RAG_IR =
      List.of(ARXIV, OPENREVIEW, SEMANTIC_SCHOLAR, HUGGING_FACE, HF_DATASETS, GITHUB);

  /** Sources whose results carry no year, so a year range does not hide them. */
  static final Set<CatalogSource> UNDATED = Set.of(WEBPAGE, WIKIPEDIA, WIKISOURCE, WIKIDATA);
}

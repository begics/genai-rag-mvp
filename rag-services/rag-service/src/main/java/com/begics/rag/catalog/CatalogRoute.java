package com.begics.rag.catalog;

import static com.begics.rag.catalog.CatalogSource.ARXIV;
import static com.begics.rag.catalog.CatalogSource.CLINICAL_TRIALS;
import static com.begics.rag.catalog.CatalogSource.COURTLISTENER;
import static com.begics.rag.catalog.CatalogSource.CROSSREF;
import static com.begics.rag.catalog.CatalogSource.DOAJ;
import static com.begics.rag.catalog.CatalogSource.EUROPE_PMC;
import static com.begics.rag.catalog.CatalogSource.EUR_LEX;
import static com.begics.rag.catalog.CatalogSource.FEDLEX;
import static com.begics.rag.catalog.CatalogSource.GITHUB;
import static com.begics.rag.catalog.CatalogSource.HACKER_NEWS;
import static com.begics.rag.catalog.CatalogSource.HAL_THESES;
import static com.begics.rag.catalog.CatalogSource.HUGGING_FACE;
import static com.begics.rag.catalog.CatalogSource.INTERNET_ARCHIVE;
import static com.begics.rag.catalog.CatalogSource.MAVEN_CENTRAL;
import static com.begics.rag.catalog.CatalogSource.NVD;
import static com.begics.rag.catalog.CatalogSource.OPENALEX;
import static com.begics.rag.catalog.CatalogSource.OPENALEX_THESES;
import static com.begics.rag.catalog.CatalogSource.OPENFDA;
import static com.begics.rag.catalog.CatalogSource.OPENREVIEW;
import static com.begics.rag.catalog.CatalogSource.SEC_EDGAR;
import static com.begics.rag.catalog.CatalogSource.SEMANTIC_SCHOLAR;
import static com.begics.rag.catalog.CatalogSource.STACK_OVERFLOW;
import static com.begics.rag.catalog.CatalogSource.WIKIPEDIA;
import static com.begics.rag.catalog.CatalogSource.ZENODO;

import java.util.List;
import java.util.regex.Pattern;

/**
 * The "Automatic" catalog choice: the topic's words pick a field, and the field a set of catalogs. Checked in this
 * order; a topic that names no field is searched as a scientific one.
 */
public enum CatalogRoute {
  FINANCE("Finance", "10-k|10-q|8-k|sec|edgar|earnings|revenue|cik|balance sheet|quarterly report|annual report"
      + "|proxy statement|nasdaq|nyse|geschäftsbericht|jahresbericht",
      List.of(SEC_EDGAR, WIKIPEDIA, INTERNET_ARCHIVE)),
  LEGAL("Legal", "court|lawsuit|docket|subpoena|deposition|statute|indictment|verdict|plaintiff|defendant"
      + "|litigation|gdpr|eur-lex|celex|fedlex|revdsg|fadp|dsg|directive|regulation|cjeu|ai act|case law|urteil"
      + "|gericht|verordnung|richtlinie|gesetz|dsgvo|règlement|directive",
      List.of(EUR_LEX, FEDLEX, COURTLISTENER, WIKIPEDIA, INTERNET_ARCHIVE)),
  SECURITY("Security", "cve|vulnerability|vulnerabilities|exploit|cvss|nvd|rce|xss|sqli|advisory|zero-day|malware"
      + "|log4j|openssl|sicherheitslücke|schwachstelle",
      List.of(NVD, GITHUB, STACK_OVERFLOW, ARXIV)),
  THESES("Theses", "thesis|theses|dissertation|phd|doctoral|masters|master's|doktorarbeit|masterarbeit|thèse",
      List.of(OPENALEX_THESES, HAL_THESES)),
  RAG_IR("RAG and IR research", "retrieval-augmented|retrieval augmented|rag|dense retrieval|sparse retrieval|bm25"
      + "|re-ranking|reranking|reranker|rerankers|vector search|vector database|information retrieval|sigir|trec"
      + "|beir|ms marco|colbert|splade|hybrid search|query expansion|hyde|embedding model|embedding models",
      CatalogSource.RAG_IR),
  CODE("Code", "exception|stacktrace|stack trace|java|python|typescript|javascript|rust|golang|docker|kubernetes"
      + "|maven|gradle|npm|api|sdk|library|framework|github|compile|spring boot|multi-agent|mcp|langgraph|autogen",
      List.of(GITHUB, STACK_OVERFLOW, MAVEN_CENTRAL, HACKER_NEWS, ARXIV, HUGGING_FACE)),
  BIOMED("Biomedical", "clinical|crispr|gene|genes|protein|cancer|medical|patient|patients|therapy|biomedical"
      + "|genome|rna|dna|disease|fda|drug|drugs|dosage|trial|trials|vaccine|adverse|insulin|diabetes|klinisch"
      + "|medikament|krankheit|impfstoff",
      List.of(EUROPE_PMC, CLINICAL_TRIALS, OPENFDA, OPENALEX, CROSSREF, DOAJ, WIKIPEDIA)),
  SCIENTIFIC("Scientific", null,
      List.of(ARXIV, OPENALEX, CROSSREF, DOAJ, SEMANTIC_SCHOLAR, EUROPE_PMC, HUGGING_FACE, OPENREVIEW, ZENODO, WIKIPEDIA));

  private final String label;
  private final Pattern hint;
  private final List<CatalogSource> sources;

  CatalogRoute(String label, String words, List<CatalogSource> sources) {
    this.label = label;
    this.hint = words == null ? null
        : Pattern.compile("(?iu)(?<![\\p{L}\\p{N}])(?:" + words + ")(?![\\p{L}\\p{N}])");
    this.sources = sources;
  }

  public String label() {
    return label;
  }

  public List<CatalogSource> sources() {
    return sources;
  }

  /** The field a search's topic and author point to. */
  public static CatalogRoute of(CatalogQuery query) {
    String text = query.combined();
    for (CatalogRoute route : values()) {
      if (route.hint != null && route.hint.matcher(text).find()) return route;
    }
    return SCIENTIFIC;
  }
}

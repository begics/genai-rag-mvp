package com.begics.rag.preparation.scholarly;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.failure.DocumentLimits;
import com.begics.rag.preparation.DocumentUploadService;
import com.begics.rag.store.ScholarlySourceStore;
import com.begics.rag.store.ScholarlySourceStore.Claim;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.server.ResponseStatusException;

/**
 * Imports an open-access paper from arXiv or by DOI into a workspace as an ordinary PDF upload, which is then
 * screened and reviewed like any other file. Each paper is imported once per workspace: a repeat returns the
 * first import without contacting the source, and a request that arrives while the same paper is downloading is
 * refused with 409. Papers whose licence is missing or not on the allowed list are refused before download.
 */
public class ScholarlyImportService {
  static final String ARXIV = "ARXIV";
  static final String UNPAYWALL = "UNPAYWALL_OA";
  static final Duration STALE_CLAIM = Duration.ofMinutes(10);
  private static final Logger log = LoggerFactory.getLogger(ScholarlyImportService.class);
  private static final byte[] PDF_SIGNATURE = "%PDF-".getBytes(StandardCharsets.US_ASCII);

  private final boolean enabled;
  private final ArxivClient arxiv;
  private final UnpaywallClient unpaywall;
  private final SafeHttpFetcher fetcher;
  private final LicensePolicy licenses;
  private final ScholarlySourceStore sources;
  private final DocumentUploadService uploads;
  private final TransactionOperations transactions;
  private final DocumentLimits limits;
  private final OpenTextSources openTexts;

  public ScholarlyImportService(boolean enabled, ArxivClient arxiv, UnpaywallClient unpaywall,
      SafeHttpFetcher fetcher, LicensePolicy licenses, ScholarlySourceStore sources,
      DocumentUploadService uploads, TransactionOperations transactions, DocumentLimits limits) {
    this(enabled, arxiv, unpaywall, fetcher, licenses, sources, uploads, transactions, limits, null);
  }

  public ScholarlyImportService(boolean enabled, ArxivClient arxiv, UnpaywallClient unpaywall,
      SafeHttpFetcher fetcher, LicensePolicy licenses, ScholarlySourceStore sources,
      DocumentUploadService uploads, TransactionOperations transactions, DocumentLimits limits,
      OpenTextSources openTexts) {
    this.openTexts = openTexts;
    this.enabled = enabled;
    this.arxiv = arxiv;
    this.unpaywall = unpaywall;
    this.fetcher = fetcher;
    this.licenses = licenses;
    this.sources = sources;
    this.uploads = uploads;
    this.transactions = transactions;
    this.limits = limits;
  }

  /** The upload, and whether this request created it (false when the paper was already imported). */
  public record Result(ApiModels.UploadResponse upload, boolean created) {}

  /** Which imports this server accepts; clients use it to show or hide the import control. */
  public record Availability(boolean arxiv, boolean doi, boolean catalogText) {
    public Availability(boolean arxiv, boolean doi) {
      this(arxiv, doi, false);
    }
  }

  public Availability availability() {
    return new Availability(enabled, enabled && unpaywall.configured(), enabled && openTexts != null);
  }

  /**
   * Imports an openly licensed text that catalog search found (a Gutenberg book, an Internet Archive text, a clinical
   * study, a drug label or an EU act), fetched again by its identifier from the source itself.
   */
  public Result importCatalogText(String sourceName, String rawId, UUID workspaceId, String subject) {
    requireEnabled();
    if (openTexts == null) {
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Importing catalog texts is turned off");
    }
    OpenTextSources.Source source = OpenTextSources.Source.of(sourceName);
    String id = source.checkedId(rawId);
    String label = source.name().toLowerCase(java.util.Locale.ROOT).replace('_', '-') + "-" + id;
    return importItem(source.name(), id, () -> {
      OpenTextSources.OpenText text = openTexts.fetch(source, id);
      String filename = filename(text.title(), label, text.extension());
      return new Fetched(new FetchedText(filename, contentType(text.extension()), text.content()),
          new PaperMetadata(text.title(), text.authors(), text.year(), text.license(), text.url(), null), () -> { });
    }, workspaceId, subject);
  }

  public Result importArxiv(String input, UUID workspaceId, String subject) {
    requireEnabled();
    return importArxivId(PaperIds.arxiv(input), workspaceId, subject);
  }

  public Result importDoi(String input, UUID workspaceId, String subject) {
    requireEnabled();
    String doi = PaperIds.doi(input);
    var arxivId = PaperIds.arxivFromDoi(doi);
    if (arxivId.isPresent()) {
      return importArxivId(arxivId.get(), workspaceId, subject);
    }
    return importPaper(UNPAYWALL, doi, "doi-" + doi, () -> unpaywall.metadata(doi), workspaceId, subject);
  }

  private Result importArxivId(PaperIds.ArxivId id, UUID workspaceId, String subject) {
    return importPaper(ARXIV, id.id(), "arXiv-" + id.id(), () -> arxiv.metadata(id), workspaceId, subject);
  }

  private void requireEnabled() {
    if (!enabled) {
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
          "Importing papers is turned off on this server");
    }
  }

  /** A file to upload, what the source says about it, and how to remove its temporary data. */
  private record Fetched(org.springframework.web.multipart.MultipartFile file, PaperMetadata metadata,
                         Runnable cleanup) {}

  private Result importPaper(String sourceType, String externalId, String fileLabel,
      Supplier<PaperMetadata> lookup, UUID workspaceId, String subject) {
    return importItem(sourceType, externalId, () -> {
      PaperMetadata metadata = lookup.get();
      if (!licenses.allows(metadata.license())) {
        log.info("Refused {} import of {}: licence not allowed", sourceType, externalId);
        throw ScholarlyErrors.licenseRefused(metadata.license());
      }
      Path download = null;
      try {
        download = Files.createTempFile("scholarly-import-", ".pdf");
        long size = download(metadata, download);
        Path downloaded = download;
        return new Fetched(new DownloadedPdf(download, filename(metadata.title(), fileLabel), size), metadata,
            () -> delete(downloaded));
      } catch (IOException failure) {
        delete(download);
        throw new IllegalStateException("Could not buffer the downloaded paper", failure);
      } catch (RuntimeException failure) {
        delete(download);
        throw failure;
      }
    }, workspaceId, subject);
  }

  private Result importItem(String sourceType, String externalId, Supplier<Fetched> fetch, UUID workspaceId,
      String subject) {
    Claim claim = sources.claim(workspaceId, sourceType, externalId, subject, STALE_CLAIM);
    if (claim instanceof Claim.Existing existing) {
      var imported = existing.imported();
      return new Result(new ApiModels.UploadResponse(
          imported.objectKey(), imported.filename(), contentTypeOf(imported.filename()), imported.sizeBytes(), true),
          false);
    }
    if (claim instanceof Claim.InProgress) {
      throw new ResponseStatusException(HttpStatus.CONFLICT,
          "This item is already being imported into this workspace. Try again in a minute.");
    }
    UUID token = ((Claim.Claimed) claim).token();
    boolean completed = false;
    Fetched fetched = null;
    try {
      fetched = fetch.get();
      PaperMetadata metadata = fetched.metadata();
      var file = fetched.file();
      ApiModels.UploadResponse upload = transactions.execute(status -> {
        ApiModels.UploadResponse stored = uploads.upload(file, workspaceId, subject, null, null);
        var recorded = new ScholarlySourceStore.Provenance(
            truncate(metadata.title(), 2_000), truncate(metadata.authors(), 10_000), metadata.publishedYear(),
            truncate(metadata.license(), 500), truncate(metadata.canonicalUrl(), 2_000), stored.filename(),
            stored.sizeBytes());
        if (!sources.complete(workspaceId, sourceType, externalId, token, stored.key(), recorded)) {
          // Another request took over after this one stalled; undo this upload and let that one finish.
          throw new ResponseStatusException(HttpStatus.CONFLICT,
              "This item is already being imported into this workspace. Try again in a minute.");
        }
        return stored;
      });
      completed = true;
      return new Result(upload, true);
    } finally {
      if (!completed) {
        release(workspaceId, sourceType, externalId, token);
      }
      if (fetched != null) {
        fetched.cleanup().run();
      }
    }
  }

  private static void delete(Path path) {
    if (path == null) return;
    try {
      Files.deleteIfExists(path);
    } catch (IOException cleanup) {
      log.warn("Could not delete a temporary paper download ({})", cleanup.getClass().getSimpleName());
    }
  }

  private static String contentType(String extension) {
    return switch (extension) {
      case "md" -> "text/markdown";
      case "html" -> "text/html";
      case "pdf" -> "application/pdf";
      default -> "text/plain";
    };
  }

  private static String contentTypeOf(String filename) {
    String name = filename == null ? "" : filename.toLowerCase(java.util.Locale.ROOT);
    int dot = name.lastIndexOf('.');
    return contentType(dot < 0 ? "pdf" : name.substring(dot + 1));
  }

  private long download(PaperMetadata metadata, Path target) throws IOException {
    SafeHttpFetcher.Fetched response;
    try (OutputStream out = Files.newOutputStream(target)) {
      response = fetcher.get(metadata.pdfUrl(), "application/pdf", limits.fileBytes(), out);
    }
    if (response.status() == 429 || response.status() == 503) {
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
          "The paper's host is busy. Try again in a minute.");
    }
    if (response.status() != 200) {
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
          "The paper could not be downloaded (status " + response.status() + ")");
    }
    byte[] head;
    try (InputStream in = Files.newInputStream(target)) {
      head = in.readNBytes(PDF_SIGNATURE.length);
    }
    if (!Arrays.equals(head, PDF_SIGNATURE)) {
      throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT,
          "The source did not return a PDF for this paper");
    }
    return Files.size(target);
  }

  private void release(UUID workspaceId, String sourceType, String externalId, UUID token) {
    try {
      sources.release(workspaceId, sourceType, externalId, token);
    } catch (DataAccessException failure) {
      // The claim goes stale and can be taken over later.
      log.warn("Could not release an import claim ({})", failure.getClass().getSimpleName());
    }
  }

  /** "Title - arXiv-2401.01234.pdf", limited to characters the upload keeps and to a readable length. */
  static String filename(String title, String label) {
    return filename(title, label, "pdf");
  }

  static String filename(String title, String label, String extension) {
    String safeLabel = label.replaceAll("[^A-Za-z0-9._-]", "-");
    safeLabel = safeLabel.substring(0, Math.min(safeLabel.length(), 120));
    String safeTitle = title == null ? ""
        : ascii(title).replaceAll("[^A-Za-z0-9 ._-]", " ").replaceAll("\\s+", " ").strip();
    if (safeTitle.length() > 80) {
      safeTitle = safeTitle.substring(0, 80).strip();
    }
    safeTitle = safeTitle.replaceAll("^[. ]+|[. ]+$", "");
    return (safeTitle.isEmpty() ? "" : safeTitle + " - ") + safeLabel + "." + extension;
  }

  /**
   * Spells letters outside ASCII the way a reader expects, since the upload keeps ASCII only: German umlauts and ß as
   * ae, oe, ue and ss, other accented letters without their accent. Anything else is left for the caller to replace.
   */
  static String ascii(String text) {
    String german = text.replace("Ä", "Ae").replace("Ö", "Oe").replace("Ü", "Ue")
        .replace("ä", "ae").replace("ö", "oe").replace("ü", "ue").replace("ß", "ss");
    return java.text.Normalizer.normalize(german, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
  }

  private static String truncate(String value, int max) {
    return value == null || value.length() <= max ? value : value.substring(0, max);
  }
}

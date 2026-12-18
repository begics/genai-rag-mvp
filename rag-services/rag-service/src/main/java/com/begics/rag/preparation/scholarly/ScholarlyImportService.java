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

  public ScholarlyImportService(boolean enabled, ArxivClient arxiv, UnpaywallClient unpaywall,
      SafeHttpFetcher fetcher, LicensePolicy licenses, ScholarlySourceStore sources,
      DocumentUploadService uploads, TransactionOperations transactions, DocumentLimits limits) {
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
  public record Availability(boolean arxiv, boolean doi) {}

  public Availability availability() {
    return new Availability(enabled, enabled && unpaywall.configured());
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

  private Result importPaper(String sourceType, String externalId, String fileLabel,
      Supplier<PaperMetadata> lookup, UUID workspaceId, String subject) {
    Claim claim = sources.claim(workspaceId, sourceType, externalId, subject, STALE_CLAIM);
    if (claim instanceof Claim.Existing existing) {
      var imported = existing.imported();
      return new Result(new ApiModels.UploadResponse(
          imported.objectKey(), imported.filename(), "application/pdf", imported.sizeBytes(), true), false);
    }
    if (claim instanceof Claim.InProgress) {
      throw new ResponseStatusException(HttpStatus.CONFLICT,
          "This paper is already being imported into this workspace. Try again in a minute.");
    }
    UUID token = ((Claim.Claimed) claim).token();
    boolean completed = false;
    Path download = null;
    try {
      PaperMetadata metadata = lookup.get();
      if (!licenses.allows(metadata.license())) {
        log.info("Refused {} import of {}: licence not allowed", sourceType, externalId);
        throw ScholarlyErrors.licenseRefused(metadata.license());
      }
      download = Files.createTempFile("scholarly-import-", ".pdf");
      long size = download(metadata, download);
      String filename = filename(metadata.title(), fileLabel);
      var file = new DownloadedPdf(download, filename, size);
      ApiModels.UploadResponse upload = transactions.execute(status -> {
        ApiModels.UploadResponse stored = uploads.upload(file, workspaceId, subject, null, null);
        var recorded = new ScholarlySourceStore.Provenance(
            truncate(metadata.title(), 2_000), truncate(metadata.authors(), 10_000), metadata.publishedYear(),
            truncate(metadata.license(), 500), truncate(metadata.canonicalUrl(), 2_000), stored.filename(),
            stored.sizeBytes());
        if (!sources.complete(workspaceId, sourceType, externalId, token, stored.key(), recorded)) {
          // Another request took over after this one stalled; undo this upload and let that one finish.
          throw new ResponseStatusException(HttpStatus.CONFLICT,
              "This paper is already being imported into this workspace. Try again in a minute.");
        }
        return stored;
      });
      completed = true;
      return new Result(upload, true);
    } catch (IOException failure) {
      throw new IllegalStateException("Could not buffer the downloaded paper", failure);
    } finally {
      if (!completed) {
        release(workspaceId, sourceType, externalId, token);
      }
      if (download != null) {
        try {
          Files.deleteIfExists(download);
        } catch (IOException cleanup) {
          log.warn("Could not delete a temporary paper download ({})", cleanup.getClass().getSimpleName());
        }
      }
    }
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
    String safeLabel = label.replaceAll("[^A-Za-z0-9._-]", "-");
    safeLabel = safeLabel.substring(0, Math.min(safeLabel.length(), 120));
    String safeTitle = title == null ? "" : title.replaceAll("[^A-Za-z0-9 ._-]", " ").replaceAll("\\s+", " ").strip();
    if (safeTitle.length() > 80) {
      safeTitle = safeTitle.substring(0, 80).strip();
    }
    safeTitle = safeTitle.replaceAll("^[. ]+|[. ]+$", "");
    return (safeTitle.isEmpty() ? "" : safeTitle + " - ") + safeLabel + ".pdf";
  }

  private static String truncate(String value, int max) {
    return value == null || value.length() <= max ? value : value.substring(0, max);
  }
}

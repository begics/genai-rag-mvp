package com.begics.rag.preparation.scholarly;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.begics.rag.contract.ApiModels.UploadResponse;
import com.begics.rag.failure.DocumentLimits;
import com.begics.rag.preparation.DocumentUploadService;
import com.begics.rag.store.ScholarlySourceStore;
import com.begics.rag.store.ScholarlySourceStore.Claim;
import com.begics.rag.testsupport.StubServer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

class ScholarlyImportServiceTest {
  private static final UUID WORKSPACE = UUID.randomUUID();
  private static final UUID TOKEN = UUID.randomUUID();
  private static final byte[] PDF = "%PDF-1.7\n1 0 obj\n".getBytes(StandardCharsets.US_ASCII);

  private final ArxivClient arxiv = mock(ArxivClient.class);
  private final UnpaywallClient unpaywall = mock(UnpaywallClient.class);
  private final ScholarlySourceStore sources = mock(ScholarlySourceStore.class);
  private final DocumentUploadService uploads = mock(DocumentUploadService.class);
  private StubServer server;
  private SafeHttpFetcher fetcher;
  private ScholarlyImportService imports;

  @BeforeEach
  void start() throws Exception {
    server = new StubServer();
    fetcher = LoopbackFetcher.create();
    imports = service(true);
    when(sources.claim(eq(WORKSPACE), any(), any(), eq("alice"), any())).thenReturn(new Claim.Claimed(TOKEN));
    when(sources.complete(any(), any(), any(), any(), any(), any())).thenReturn(true);
    when(uploads.upload(any(), eq(WORKSPACE), eq("alice"), isNull(), isNull())).thenAnswer(call -> {
      MultipartFile file = call.getArgument(0);
      byte[] bytes = file.getBytes();
      return new UploadResponse("uploads/" + WORKSPACE + "/k/" + file.getOriginalFilename(),
          file.getOriginalFilename(), file.getContentType(), bytes.length, true);
    });
  }

  @AfterEach
  void stop() throws Exception {
    fetcher.close();
    server.close();
  }

  private ScholarlyImportService service(boolean enabled) {
    return new ScholarlyImportService(enabled, arxiv, unpaywall, fetcher,
        new LicensePolicy(LicensePolicy.DEFAULT_ALLOWED), sources, uploads, TransactionOperations.withoutTransaction(),
        new DocumentLimits(1_000, 50, 262_144_000, 1_000_000_000, 1_000_000_000, 2_500_000));
  }

  private PaperMetadata paper(String license, String path) {
    return new PaperMetadata("Attention Is All You Need", "Ashish Vaswani; Noam Shazeer", 2017, license,
        "https://arxiv.org/abs/1706.03762", server.uri(path));
  }

  private void servePdf(byte[] body) {
    server.on("/pdf", exchange -> StubServer.respond(exchange, 200, "application/pdf", body));
  }

  private static void assertStatus(Throwable failure, HttpStatus status) {
    assertThat(failure).isInstanceOfSatisfying(ResponseStatusException.class,
        refused -> assertThat(refused.getStatusCode()).isEqualTo(status));
  }

  @Test
  void importsAnArxivPaperAsAnUploadAndRecordsItsProvenance() {
    servePdf(PDF);
    when(arxiv.metadata(new PaperIds.ArxivId("1706.03762", 2017)))
        .thenReturn(paper("http://arxiv.org/licenses/nonexclusive-distrib/1.0/", "/pdf"));

    var result = imports.importArxiv("arXiv:1706.03762v7", WORKSPACE, "alice");

    assertThat(result.created()).isTrue();
    assertThat(result.upload().filename()).isEqualTo("Attention Is All You Need - arXiv-1706.03762.pdf");
    assertThat(result.upload().sizeBytes()).isEqualTo(PDF.length);
    var provenance = ArgumentCaptor.forClass(ScholarlySourceStore.Provenance.class);
    verify(sources).claim(eq(WORKSPACE), eq("ARXIV"), eq("1706.03762"), eq("alice"),
        eq(ScholarlyImportService.STALE_CLAIM));
    verify(sources).complete(eq(WORKSPACE), eq("ARXIV"), eq("1706.03762"), eq(TOKEN), eq(result.upload().key()),
        provenance.capture());
    assertThat(provenance.getValue()).isEqualTo(new ScholarlySourceStore.Provenance("Attention Is All You Need",
        "Ashish Vaswani; Noam Shazeer", 2017, "http://arxiv.org/licenses/nonexclusive-distrib/1.0/",
        "https://arxiv.org/abs/1706.03762", result.upload().filename(), PDF.length));
    verify(sources, never()).release(any(), any(), any(), any());
  }

  @Test
  void importsACatalogTextAsATextUploadWithItsProvenanceAndReusesItLater() {
    OpenTextSources texts = mock(OpenTextSources.class);
    when(texts.fetch(OpenTextSources.Source.CLINICAL_TRIALS, "NCT01045447")).thenReturn(new OpenTextSources.OpenText(
        "Insulin study: a/b", "Novo Nordisk A/S", 2010, "public-domain (ClinicalTrials.gov)",
        "https://clinicaltrials.gov/study/NCT01045447", "md", "# Insulin study\n".getBytes(StandardCharsets.UTF_8)));
    var withTexts = new ScholarlyImportService(true, arxiv, unpaywall, fetcher,
        new LicensePolicy(LicensePolicy.DEFAULT_ALLOWED), sources, uploads, TransactionOperations.withoutTransaction(),
        new DocumentLimits(1_000, 50, 262_144_000, 1_000_000_000, 1_000_000_000, 2_500_000), texts);
    assertThat(withTexts.availability().catalogText()).isTrue();
    assertThat(imports.availability().catalogText()).isFalse();

    var result = withTexts.importCatalogText("clinical_trials", " NCT01045447 ", WORKSPACE, "alice");

    assertThat(result.created()).isTrue();
    assertThat(result.upload().filename()).isEqualTo("Insulin study a b - clinical-trials-NCT01045447.md");
    assertThat(result.upload().contentType()).isEqualTo("text/markdown");
    var provenance = ArgumentCaptor.forClass(ScholarlySourceStore.Provenance.class);
    verify(sources).complete(eq(WORKSPACE), eq("CLINICAL_TRIALS"), eq("NCT01045447"), eq(TOKEN),
        eq(result.upload().key()), provenance.capture());
    assertThat(provenance.getValue().license()).isEqualTo("public-domain (ClinicalTrials.gov)");
    assertThat(provenance.getValue().publishedYear()).isEqualTo(2010);

    when(sources.claim(eq(WORKSPACE), eq("GUTENBERG"), eq("1342"), eq("alice"), any()))
        .thenReturn(new Claim.Existing(new ScholarlySourceStore.Imported("uploads/k/b.txt", "b.txt", 7)));
    var again = withTexts.importCatalogText("GUTENBERG", "1342", WORKSPACE, "alice");
    assertThat(again.created()).isFalse();
    assertThat(again.upload().contentType()).isEqualTo("text/plain");
    verify(texts, never()).fetch(eq(OpenTextSources.Source.GUTENBERG), any());
  }

  @Test
  void aRefusedCatalogTextReleasesItsClaimAndImportsCanBeOff() {
    OpenTextSources texts = mock(OpenTextSources.class);
    when(texts.fetch(any(), any())).thenThrow(new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "licence"));
    var withTexts = new ScholarlyImportService(true, arxiv, unpaywall, fetcher,
        new LicensePolicy(LicensePolicy.DEFAULT_ALLOWED), sources, uploads, TransactionOperations.withoutTransaction(),
        new DocumentLimits(1_000, 50, 262_144_000, 1_000_000_000, 1_000_000_000, 2_500_000), texts);

    assertStatus(catchThrowable(() -> withTexts.importCatalogText("GUTENBERG", "1", WORKSPACE, "alice")),
        HttpStatus.UNPROCESSABLE_CONTENT);
    verify(sources).release(WORKSPACE, "GUTENBERG", "1", TOKEN);
    verifyNoInteractions(uploads);
    assertStatus(catchThrowable(() -> imports.importCatalogText("GUTENBERG", "1", WORKSPACE, "alice")),
        HttpStatus.SERVICE_UNAVAILABLE);
    assertStatus(catchThrowable(() -> withTexts.importCatalogText("ARXIV", "1", WORKSPACE, "alice")),
        HttpStatus.BAD_REQUEST);
  }

  @Test
  void anAlreadyImportedPaperIsReturnedWithoutContactingTheSource() {
    when(sources.claim(eq(WORKSPACE), eq("ARXIV"), eq("1706.03762"), eq("alice"), any()))
        .thenReturn(new Claim.Existing(new ScholarlySourceStore.Imported("uploads/k/a.pdf", "a.pdf", 42)));

    var result = imports.importArxiv("1706.03762", WORKSPACE, "alice");

    assertThat(result.created()).isFalse();
    assertThat(result.upload()).isEqualTo(new UploadResponse("uploads/k/a.pdf", "a.pdf", "application/pdf", 42, true));
    verifyNoInteractions(arxiv, uploads);
    assertThat(server.requests).isEmpty();
  }

  @Test
  void aPaperThatIsBeingImportedByAnotherRequestIsAConflict() {
    when(sources.claim(any(), any(), any(), any(), any())).thenReturn(new Claim.InProgress());

    assertStatus(catchThrowable(() -> imports.importArxiv("1706.03762", WORKSPACE, "alice")), HttpStatus.CONFLICT);
    verifyNoInteractions(arxiv, uploads);
    verify(sources, never()).release(any(), any(), any(), any());
  }

  @Test
  void aMissingOrUnlistedLicenceIsRefusedBeforeDownloadAndTheClaimIsReleased() {
    servePdf(PDF);
    when(arxiv.metadata(any())).thenReturn(paper(null, "/pdf"));
    var failure = catchThrowable(() -> imports.importArxiv("1706.03762", WORKSPACE, "alice"));
    assertStatus(failure, HttpStatus.UNPROCESSABLE_CONTENT);
    assertThat(failure).hasMessageContaining("licence: none given");

    when(arxiv.metadata(any())).thenReturn(paper("http://example.org/all-rights-reserved", "/pdf"));
    assertStatus(catchThrowable(() -> imports.importArxiv("1706.03762", WORKSPACE, "alice")),
        HttpStatus.UNPROCESSABLE_CONTENT);

    assertThat(server.requests).isEmpty();
    verifyNoInteractions(uploads);
    verify(sources, org.mockito.Mockito.times(2)).release(WORKSPACE, "ARXIV", "1706.03762", TOKEN);
  }

  @Test
  void aBodyThatIsNotAPdfIsRefusedEvenWhenItClaimsToBeOne() {
    servePdf("<html>Please log in</html>".getBytes(StandardCharsets.UTF_8));
    when(arxiv.metadata(any())).thenReturn(paper("cc-by", "/pdf"));

    assertStatus(catchThrowable(() -> imports.importArxiv("1706.03762", WORKSPACE, "alice")),
        HttpStatus.UNPROCESSABLE_CONTENT);
    verifyNoInteractions(uploads);
    verify(sources).release(WORKSPACE, "ARXIV", "1706.03762", TOKEN);
  }

  @Test
  void aPdfOverTheUploadLimitOrAFailedDownloadReleasesTheClaim() {
    server.on("/big", exchange -> StubServer.respond(exchange, 200, "application/pdf", new byte[1_001]));
    server.on("/gone", exchange -> StubServer.respond(exchange, 404, "text/plain", "gone"));
    server.on("/busy", exchange -> StubServer.respond(exchange, 503, "text/plain", "busy"));

    when(arxiv.metadata(any())).thenReturn(paper("cc-by", "/big"));
    assertStatus(catchThrowable(() -> imports.importArxiv("1706.03762", WORKSPACE, "alice")),
        HttpStatus.CONTENT_TOO_LARGE);
    when(arxiv.metadata(any())).thenReturn(paper("cc-by", "/gone"));
    assertStatus(catchThrowable(() -> imports.importArxiv("1706.03762", WORKSPACE, "alice")),
        HttpStatus.BAD_GATEWAY);
    when(arxiv.metadata(any())).thenReturn(paper("cc-by", "/busy"));
    assertStatus(catchThrowable(() -> imports.importArxiv("1706.03762", WORKSPACE, "alice")),
        HttpStatus.SERVICE_UNAVAILABLE);

    verifyNoInteractions(uploads);
    verify(sources, org.mockito.Mockito.times(3)).release(WORKSPACE, "ARXIV", "1706.03762", TOKEN);
  }

  @Test
  void aSourceFailureReleasesTheClaim() {
    when(arxiv.metadata(any())).thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "no paper"));

    assertStatus(catchThrowable(() -> imports.importArxiv("1706.03762", WORKSPACE, "alice")), HttpStatus.NOT_FOUND);
    verify(sources).release(WORKSPACE, "ARXIV", "1706.03762", TOKEN);
  }

  @Test
  void anUploadThatFailsReleasesTheClaimAndLeavesNoTemporaryFile() throws Exception {
    servePdf(PDF);
    when(arxiv.metadata(any())).thenReturn(paper("cc-by", "/pdf"));
    AtomicReference<String> seen = new AtomicReference<>();
    when(uploads.upload(any(), any(), any(), any(), any())).thenAnswer(call -> {
      MultipartFile file = call.getArgument(0);
      try (var in = file.getInputStream()) {
        seen.set(new String(in.readAllBytes(), StandardCharsets.US_ASCII));
      }
      throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "quota");
    });
    long before = temporaryDownloads();

    assertStatus(catchThrowable(() -> imports.importArxiv("1706.03762", WORKSPACE, "alice")),
        HttpStatus.CONTENT_TOO_LARGE);
    assertThat(seen.get()).startsWith("%PDF-");
    verify(sources).release(WORKSPACE, "ARXIV", "1706.03762", TOKEN);
    assertThat(temporaryDownloads()).isEqualTo(before);
  }

  @Test
  void aClaimTakenOverWhileDownloadingIsAConflictAndIsNotReleasedByTheLoser() {
    servePdf(PDF);
    when(arxiv.metadata(any())).thenReturn(paper("cc-by", "/pdf"));
    when(sources.complete(any(), any(), any(), any(), any(), any())).thenReturn(false);

    assertStatus(catchThrowable(() -> imports.importArxiv("1706.03762", WORKSPACE, "alice")), HttpStatus.CONFLICT);
    // Releasing with this request's token is a no-op in the store once another request holds the claim.
    verify(sources).release(WORKSPACE, "ARXIV", "1706.03762", TOKEN);
  }

  @Test
  void aDoiIsResolvedThroughUnpaywallButAnArxivDoiGoesToArxiv() {
    servePdf(PDF);
    when(unpaywall.metadata("10.1371/journal.pone.0000308")).thenReturn(new PaperMetadata(
        "The Problem: of X?", null, 2007, "cc-by", "https://doi.org/10.1371/journal.pone.0000308", server.uri("/pdf")));
    when(arxiv.metadata(new PaperIds.ArxivId("1706.03762", 2017))).thenReturn(paper("cc-by", "/pdf"));

    var doi = imports.importDoi("https://doi.org/10.1371/JOURNAL.PONE.0000308", WORKSPACE, "alice");
    var viaArxiv = imports.importDoi("10.48550/arXiv.1706.03762", WORKSPACE, "alice");

    assertThat(doi.upload().filename()).isEqualTo("The Problem of X - doi-10.1371-journal.pone.0000308.pdf");
    verify(sources).claim(eq(WORKSPACE), eq("UNPAYWALL_OA"), eq("10.1371/journal.pone.0000308"), eq("alice"), any());
    assertThat(viaArxiv.upload().filename()).endsWith("arXiv-1706.03762.pdf");
    verify(sources).claim(eq(WORKSPACE), eq("ARXIV"), eq("1706.03762"), eq("alice"), any());
  }

  @Test
  void reportsArxivWhenTurnedOnAndDoiOnlyWithAnUnpaywallContact() {
    assertThat(imports.availability()).isEqualTo(new ScholarlyImportService.Availability(true, false));
    when(unpaywall.configured()).thenReturn(true);
    assertThat(imports.availability()).isEqualTo(new ScholarlyImportService.Availability(true, true));
    assertThat(service(false).availability()).isEqualTo(new ScholarlyImportService.Availability(false, false));
  }

  @Test
  void nothingHappensWhileTheImportIsTurnedOff() {
    var off = service(false);
    assertStatus(catchThrowable(() -> off.importArxiv("1706.03762", WORKSPACE, "alice")),
        HttpStatus.SERVICE_UNAVAILABLE);
    assertStatus(catchThrowable(() -> off.importDoi("10.1000/x", WORKSPACE, "alice")),
        HttpStatus.SERVICE_UNAVAILABLE);
    verifyNoInteractions(sources, arxiv, unpaywall, uploads);
  }

  @Test
  void invalidIdentifiersAreRefusedBeforeAnyClaim() {
    assertStatus(catchThrowable(() -> imports.importArxiv("../etc", WORKSPACE, "alice")), HttpStatus.BAD_REQUEST);
    assertStatus(catchThrowable(() -> imports.importDoi("not-a-doi", WORKSPACE, "alice")), HttpStatus.BAD_REQUEST);
    verifyNoInteractions(sources);
  }

  @Test
  void filenamesKeepOnlyCharactersTheUploadKeepsAndStayShort() {
    // Letters outside ASCII are spelt out, not dropped ("Über" was once "ber").
    assertThat(ScholarlyImportService.filename("Über die Theorie (1905)", "arXiv-hep-th/9901001"))
        .isEqualTo("Ueber die Theorie 1905 - arXiv-hep-th-9901001.pdf");
    assertThat(ScholarlyImportService.filename(
        "Bundesgesetz vom 25. September 2020 über den Datenschutz (Datenschutzgesetz, DSG)", "fedlex-235.1", "html"))
        .isEqualTo("Bundesgesetz vom 25. September 2020 ueber den Datenschutz Datenschutzgesetz DSG - fedlex-235.1.html");
    assertThat(ScholarlyImportService.filename("Société générale, Straße und Ökologie", "x"))
        .isEqualTo("Societe generale Strasse und Oekologie - x.pdf");
    assertThat(ScholarlyImportService.filename(null, "doi-10.1000/x")).isEqualTo("doi-10.1000-x.pdf");
    assertThat(ScholarlyImportService.filename("...", "arXiv-1706.03762")).isEqualTo("arXiv-1706.03762.pdf");
    assertThat(ScholarlyImportService.filename("a".repeat(300), "doi-" + "b".repeat(300)))
        .hasSizeLessThanOrEqualTo(80 + 3 + 120 + 4);
  }

  private static long temporaryDownloads() throws Exception {
    try (var files = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
      return files.filter(path -> path.getFileName().toString().startsWith("scholarly-import-")).count();
    }
  }
}

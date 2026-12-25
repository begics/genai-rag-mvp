package com.begics.rag.preparation.scholarly;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.MigratedDatabase;
import com.begics.rag.contract.FileWorkflowDocumentAccess;
import com.begics.rag.failure.DocumentLimits;
import com.begics.rag.domain.SpeechTranscription;
import com.begics.rag.preparation.DocumentUploadService;
import com.begics.rag.preparation.StorageQuotaService;
import com.begics.rag.storage.S3ObjectWriter;
import com.begics.rag.store.IndexingJobStore;
import com.begics.rag.store.ScholarlySourceStore;
import com.begics.rag.store.UploadedObjectStore;
import com.begics.rag.testsupport.PostgresDatabase;
import com.begics.rag.testsupport.SharedPostgres;
import com.begics.rag.testsupport.StoreTestData;
import com.begics.rag.testsupport.StubServer;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/** Imports against a real schema and the real upload path; only object storage and the sources are stubbed. */
class ScholarlyImportIT {
  static final PostgresDatabase POSTGRES = SharedPostgres.newDatabase();
  private static final byte[] PDF = "%PDF-1.7\n% scholarly import test\n".getBytes(StandardCharsets.US_ASCII);

  private final S3ObjectWriter objects = mock(S3ObjectWriter.class);
  private final ExecutorService executor = Executors.newFixedThreadPool(2);
  private JdbcTemplate jdbc;
  private StubServer server;
  private SafeHttpFetcher fetcher;
  private ScholarlySourceStore sources;
  private StorageQuotaService quota;
  private UUID workspace;
  private volatile Runnable beforePdf = () -> {};

  @BeforeEach
  void setUp() throws Exception {
    jdbc = new JdbcTemplate(MigratedDatabase.reset(POSTGRES, 3));
    sources = new ScholarlySourceStore(jdbc);
    workspace = ownedWorkspace("alice");
    byte[] record;
    try (InputStream in = getClass().getResourceAsStream("/scholarly/arxiv-1706.03762.xml")) {
      record = in.readAllBytes();
    }
    server = new StubServer()
        .on("/oai", exchange -> StubServer.respond(exchange, 200, "text/xml", record))
        .on("/pdf", exchange -> {
          beforePdf.run();
          StubServer.respond(exchange, 200, "application/pdf", PDF);
        });
    fetcher = LoopbackFetcher.create();
  }

  @AfterEach
  void tearDown() throws Exception {
    executor.shutdownNow();
    fetcher.close();
    server.close();
  }

  private UUID ownedWorkspace(String owner) {
    UUID id = StoreTestData.workspace(jdbc, owner + "-papers");
    jdbc.update("insert into workspace_members(workspace_id, subject, role) values (?, ?, 'OWNER')", id, owner);
    return id;
  }

  private ScholarlyImportService service(DocumentLimits limits) {
    var transactions = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
    quota = new StorageQuotaService(jdbc, objects, mock(FileWorkflowDocumentAccess.class),
        mock(IndexingJobStore.class), mock(SpeechTranscription.class), limits, sources);
    var uploads = new DocumentUploadService(objects, new UploadedObjectStore(jdbc), quota,
        mock(SpeechTranscription.class), transactions, limits);
    var arxiv = new ArxivClient(fetcher, server.uri("/oai"), URI.create(server.uri("/pdf").toString()),
        Duration.ZERO, Duration.ofSeconds(1));
    var licenses = new LicensePolicy(LicensePolicy.DEFAULT_ALLOWED);
    var openTexts = new OpenTextSources(fetcher, tools.jackson.databind.json.JsonMapper.builder().build(),
        new OpenTextSources.Endpoints(server.uri("/gutendex/"), "127.0.0.1", server.uri("/archive/"),
            server.uri("/ct/"), server.uri("/fda"), server.uri("/eurlex"), server.uri("/fedlex"), "127.0.0.1"));
    return new ScholarlyImportService(true, arxiv, mock(UnpaywallClient.class), fetcher, licenses, sources, uploads,
        transactions, limits, openTexts);
  }

  private ScholarlyImportService service() {
    return service(DocumentLimits.defaults());
  }

  private long count(String sql, Object... args) {
    return jdbc.queryForObject(sql, Long.class, args);
  }

  private static void assertStatus(Throwable failure, HttpStatus status) {
    assertThat(failure).isInstanceOfSatisfying(ResponseStatusException.class,
        refused -> assertThat(refused.getStatusCode()).isEqualTo(status));
  }

  @Test
  void importsAPaperOnceAndRecordsWhereItCameFrom() {
    var imports = service();

    var first = imports.importArxiv("1706.03762v7", workspace, "alice");
    int requestsAfterFirst = server.requests.size();
    var again = imports.importArxiv("https://arxiv.org/abs/1706.03762v2", workspace, "alice");

    assertThat(first.created()).isTrue();
    assertThat(again.created()).isFalse();
    assertThat(again.upload()).isEqualTo(first.upload());
    assertThat(first.upload().filename()).isEqualTo("Attention Is All You Need - arXiv-1706.03762.pdf");
    assertThat(first.upload().key()).startsWith("uploads/" + workspace + "/").endsWith(first.upload().filename());
    assertThat(server.requests).hasSize(requestsAfterFirst);
    verify(objects, times(1)).write(eq(first.upload().key()), eq("application/pdf"), any());
    assertThat(count("select count(*) from uploaded_objects where workspace_id = ?", workspace)).isEqualTo(1);
    var row = jdbc.queryForMap("select * from scholarly_sources where workspace_id = ?", workspace);
    assertThat(row).containsEntry("source_type", "ARXIV")
        .containsEntry("external_id", "1706.03762")
        .containsEntry("object_key", first.upload().key())
        .containsEntry("imported_by", "alice")
        .containsEntry("title", "Attention Is All You Need")
        .containsEntry("published_year", 2017)
        .containsEntry("license", "http://arxiv.org/licenses/nonexclusive-distrib/1.0/")
        .containsEntry("canonical_url", "https://arxiv.org/abs/1706.03762")
        .containsEntry("filename", first.upload().filename())
        .containsEntry("size_bytes", (long) PDF.length);
    assertThat((String) row.get("authors")).startsWith("Ashish Vaswani; Noam Shazeer");
    assertThat(row.get("imported_at")).isNotNull();
  }

  @Test
  void theStorageListingNamesTheSourceAndLicenceOfImportedPapersOnlyWhileTheFileExists() {
    var imports = service();
    var paper = imports.importArxiv("1706.03762", workspace, "alice");
    UUID other = ownedWorkspace("bob");
    imports.importArxiv("1706.03762", other, "bob");
    assertThat(sources.importedSources(workspace)).extracting(ScholarlySourceStore.Source::objectKey)
        .containsExactly(paper.upload().key());
    var notes = new S3ObjectWriter.StoredObject("uploads/" + workspace + "/notes.txt", 5);
    var stored = new S3ObjectWriter.StoredObject(paper.upload().key(), PDF.length);
    when(objects.list("uploads/" + workspace + "/")).thenReturn(java.util.List.of(notes, stored));

    var listing = quota.usage("alice", workspace);

    assertThat(listing.files()).hasSize(2);
    assertThat(listing.paperSources()).singleElement().satisfies(source -> {
      assertThat(source.key()).isEqualTo(paper.upload().key());
      assertThat(source.type()).isEqualTo("ARXIV");
      assertThat(source.externalId()).isEqualTo("1706.03762");
      assertThat(source.title()).isEqualTo("Attention Is All You Need");
      assertThat(source.authors()).startsWith("Ashish Vaswani; Noam Shazeer");
      assertThat(source.publishedYear()).isEqualTo(2017);
      assertThat(source.license()).isEqualTo("arxiv-nonexclusive-distrib");
      assertThat(source.url()).isEqualTo("https://arxiv.org/abs/1706.03762");
    });
    when(objects.list("uploads/" + workspace + "/")).thenReturn(java.util.List.of(notes));
    assertThat(quota.usage("alice", workspace).paperSources()).isEmpty();
  }

  @Test
  void eachWorkspaceImportsItsOwnCopy() {
    var imports = service();
    UUID other = ownedWorkspace("bob");

    var mine = imports.importArxiv("1706.03762", workspace, "alice");
    var theirs = imports.importArxiv("1706.03762", other, "bob");

    assertThat(theirs.created()).isTrue();
    assertThat(theirs.upload().key()).isNotEqualTo(mine.upload().key()).startsWith("uploads/" + other + "/");
  }

  @Test
  void deletingTheFileForgetsItsProvenanceSoThePaperCanBeImportedAgain() {
    var imports = service();
    var first = imports.importArxiv("1706.03762", workspace, "alice");

    quota.delete("alice", workspace, first.upload().key());

    assertThat(count("select count(*) from scholarly_sources")).isZero();
    var again = imports.importArxiv("1706.03762", workspace, "alice");
    assertThat(again.created()).isTrue();
    assertThat(again.upload().key()).isNotEqualTo(first.upload().key());
  }

  @Test
  void deletingTheWorkspaceDeletesItsProvenance() {
    service().importArxiv("1706.03762", workspace, "alice");

    jdbc.update("delete from workspaces where id = ?", workspace);

    assertThat(count("select count(*) from scholarly_sources")).isZero();
  }

  @Test
  void aSecondRequestWhileThePaperIsDownloadingIsRefusedAndNothingIsStoredTwice() throws Exception {
    var imports = service();
    var downloading = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    beforePdf = () -> {
      downloading.countDown();
      try {
        release.await(10, TimeUnit.SECONDS);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
      }
    };
    var first = executor.submit(() -> imports.importArxiv("1706.03762", workspace, "alice"));
    assertThat(downloading.await(10, TimeUnit.SECONDS)).isTrue();

    assertStatus(catchThrowable(() -> imports.importArxiv("1706.03762", workspace, "alice")), HttpStatus.CONFLICT);
    release.countDown();

    assertThat(first.get(10, TimeUnit.SECONDS).created()).isTrue();
    assertThat(count("select count(*) from uploaded_objects")).isEqualTo(1);
    verify(objects, times(1)).write(anyString(), anyString(), any());
    assertThat(imports.importArxiv("1706.03762", workspace, "alice").created()).isFalse();
  }

  @Test
  void aClaimLeftBehindByACrashIsTakenOverOnceItIsStale() {
    var imports = service();
    jdbc.update("""
        insert into scholarly_sources(workspace_id, source_type, external_id, imported_by, claim_token, claimed_at)
        values (?, 'ARXIV', '1706.03762', 'crashed', ?, now() - interval '11 minutes')
        """, workspace, UUID.randomUUID());
    jdbc.update("""
        insert into scholarly_sources(workspace_id, source_type, external_id, imported_by, claim_token)
        values (?, 'ARXIV', 'hep-th/9901001', 'busy', ?)
        """, workspace, UUID.randomUUID());

    assertThat(imports.importArxiv("1706.03762", workspace, "alice").created()).isTrue();
    assertStatus(catchThrowable(() -> imports.importArxiv("hep-th/9901001", workspace, "alice")),
        HttpStatus.CONFLICT);
    assertThat(jdbc.queryForObject("""
        select imported_by from scholarly_sources where external_id = '1706.03762'
        """, String.class)).isEqualTo("alice");
  }

  @Test
  void anImportOverTheStorageQuotaLeavesNeitherAFileNorAClaim() {
    var imports = service(new DocumentLimits(52_428_800, 50, 262_144_000, 10, 1_000_000_000, 2_500_000));

    assertStatus(catchThrowable(() -> imports.importArxiv("1706.03762", workspace, "alice")),
        HttpStatus.CONTENT_TOO_LARGE);

    assertThat(count("select count(*) from scholarly_sources")).isZero();
    assertThat(count("select count(*) from uploaded_objects")).isZero();
    verify(objects, never()).write(anyString(), anyString(), any());
  }

  @Test
  void anImportWhoseClaimWasTakenOverRollsBackItsUploadAndLeavesTheNewClaimAlone() {
    var imports = service();
    UUID newOwner = UUID.randomUUID();
    beforePdf = () -> jdbc.update("""
        update scholarly_sources set claim_token = ?, imported_by = 'bob' where external_id = '1706.03762'
        """, newOwner);

    assertStatus(catchThrowable(() -> imports.importArxiv("1706.03762", workspace, "alice")), HttpStatus.CONFLICT);

    assertThat(count("select count(*) from uploaded_objects")).isZero();
    verify(objects).delete(anyString());
    assertThat(jdbc.queryForObject("select claim_token from scholarly_sources", UUID.class)).isEqualTo(newOwner);
  }

  @Test
  void aClinicalStudyIsImportedOnceAsMarkdownAndListedWithItsSource() {
    server.on("/ct/NCT01045447", exchange -> StubServer.respond(exchange, 200, "application/json", """
        {"protocolSection":{"identificationModule":{"nctId":"NCT01045447","briefTitle":"Insulin study"},
          "statusModule":{"startDateStruct":{"date":"2010-01"}},
          "sponsorCollaboratorsModule":{"leadSponsor":{"name":"Novo Nordisk A/S"}},
          "descriptionModule":{"briefSummary":"Conducted in Africa."}}}"""));
    var imports = service();

    var first = imports.importCatalogText("CLINICAL_TRIALS", "NCT01045447", workspace, "alice");
    var again = imports.importCatalogText("CLINICAL_TRIALS", "NCT01045447", workspace, "alice");

    assertThat(first.created()).isTrue();
    assertThat(again.created()).isFalse();
    assertThat(again.upload().key()).isEqualTo(first.upload().key());
    assertThat(first.upload().filename()).isEqualTo("Insulin study - clinical-trials-NCT01045447.md");
    assertThat(count("select count(*) from uploaded_objects where workspace_id = ?", workspace)).isEqualTo(1);
    assertThat(jdbc.queryForObject("select source_type || ' ' || external_id || ' ' || published_year"
        + " from scholarly_sources", String.class)).isEqualTo("CLINICAL_TRIALS NCT01045447 2010");
    assertThat(server.requests.stream().filter(uri -> uri.getPath().startsWith("/ct/")).count()).isEqualTo(1);
  }

  @Test
  void theDatabaseOnlyAcceptsKnownImportSources() {
    for (String type : new String[] {"GUTENBERG", "INTERNET_ARCHIVE", "CLINICAL_TRIALS", "OPENFDA", "EUR_LEX", "FEDLEX"}) {
      assertThat(sources.claim(workspace, type, "x", "alice", Duration.ofMinutes(10)))
          .isInstanceOf(ScholarlySourceStore.Claim.Claimed.class);
    }
    assertThatThrownBy(() -> sources.claim(workspace, "SOMEWHERE", "x", "alice", Duration.ofMinutes(10)))
        .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
  }

  @Test
  void theStoreOnlyLetsTheClaimHolderCompleteOrRelease() {
    var first = (ScholarlySourceStore.Claim.Claimed) sources.claim(workspace, "ARXIV", "x", "alice",
        Duration.ofMinutes(10));
    var provenance = new ScholarlySourceStore.Provenance(null, null, null, null, null, "x.pdf", 1);

    sources.release(workspace, "ARXIV", "x", UUID.randomUUID());
    assertThat(sources.claim(workspace, "ARXIV", "x", "bob", Duration.ofMinutes(10)))
        .isInstanceOf(ScholarlySourceStore.Claim.InProgress.class);
    assertThat(sources.complete(workspace, "ARXIV", "x", UUID.randomUUID(), "uploads/x", provenance)).isFalse();

    sources.release(workspace, "ARXIV", "x", first.token());
    assertThat(sources.claim(workspace, "ARXIV", "x", "bob", Duration.ofMinutes(10)))
        .isInstanceOf(ScholarlySourceStore.Claim.Claimed.class);
  }
}

package com.begics.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.rag.model.DocumentRiskScreening;
import com.begics.rag.domain.DocumentLayout;
import com.begics.rag.domain.DocumentParser;
import com.begics.rag.observability.ProviderUsageRecorder;
import com.begics.rag.observability.TraceOperations;
import com.begics.rag.observability.UsageContext;
import com.begics.rag.preparation.IndexingJobService;
import com.begics.rag.retrieval.HybridRetriever;
import com.begics.rag.storage.FileMalwareScanner;
import com.jayway.jsonpath.JsonPath;
import com.zaxxer.hikari.HikariDataSource;
import java.io.ByteArrayInputStream;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;

/**
 * Starts the whole application against PostgreSQL/pgvector with the offline models and walks one
 * document through preparation, retrieval and generation. Object storage is held in memory.
 */
@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
    "rag.provider=offline",
    "management.tracing.sampling.probability=0.0"
})
@AutoConfigureMockMvc
// Close the context with the class so its job scheduler stops before the database container does.
@DirtiesContext
class RagPipelineContextIntegrationTest {
  @Container
  static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer("pgvector/pgvector:pg17")
          .withDatabaseName("rag")
          .withUsername("rag")
          .withPassword("rag");

  @DynamicPropertySource
  static void databaseProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
    registry.add("spring.datasource.username", POSTGRES::getUsername);
    registry.add("spring.datasource.password", POSTGRES::getPassword);
  }

  @Autowired
  private MockMvc mvc;
  @Autowired
  private ClientRegistrationRepository clientRegistrations;
  @Autowired
  private DataSource dataSource;
  @Autowired
  private ProviderUsageRecorder usageRecorder;
  @Autowired
  private TraceOperations traceOperations;
  @MockitoBean
  private S3Client s3;
  @MockitoBean
  private DocumentRiskScreening screening;
  @MockitoBean
  private DocumentParser parser;
  @MockitoBean
  private FileMalwareScanner malwareScanner;
  @MockitoSpyBean
  private IndexingJobService indexingJobs;
  @MockitoSpyBean
  private HybridRetriever retriever;

  private final Map<String, byte[]> objects = new ConcurrentHashMap<>();

  @BeforeEach
  void useInMemoryObjectStorageAndCleanScreening() {
    when(s3.putObject(any(PutObjectRequest.class), any(RequestBody.class))).thenAnswer(invocation -> {
      PutObjectRequest request = invocation.getArgument(0);
      RequestBody body = invocation.getArgument(1);
      try (var stream = body.contentStreamProvider().newStream()) {
        objects.put(request.key(), stream.readAllBytes());
      }
      return PutObjectResponse.builder().build();
    });
    when(s3.getObject(any(GetObjectRequest.class))).thenAnswer(invocation -> {
      GetObjectRequest request = invocation.getArgument(0);
      byte[] content = objects.get(request.key());
      if (content == null) {
        throw NoSuchKeyException.builder().message("missing " + request.key()).build();
      }
      return new ResponseInputStream<>(
          GetObjectResponse.builder().contentLength((long) content.length).build(),
          AbortableInputStream.create(new ByteArrayInputStream(content)));
    });
    when(s3.deleteObject(any(DeleteObjectRequest.class))).thenAnswer(invocation -> {
      objects.remove(invocation.<DeleteObjectRequest>getArgument(0).key());
      return DeleteObjectResponse.builder().build();
    });
    when(s3.headObject(any(HeadObjectRequest.class))).thenAnswer(invocation -> {
      byte[] content = objects.get(invocation.<HeadObjectRequest>getArgument(0).key());
      if (content == null) throw NoSuchKeyException.builder().message("missing object").build();
      return HeadObjectResponse.builder().contentLength((long) content.length).build();
    });
    when(screening.evaluate(anyString())).thenReturn(new DocumentRiskScreening.ScreeningResult(List.of()));
  }

  @Test
  void rejectsAnonymousApiCallsButExposesLiveness() throws Exception {
    for (String path : List.of("/api/pipeline-info", "/api/me", "/api/workspaces", "/api/documents",
        "/api/storage", "/api/indexing-jobs", "/api/feedback/summary", "/api/self-improvement/events")) {
      mvc.perform(get(path)).andExpect(status().isUnauthorized());
    }
    mvc.perform(post("/api/agent/query").with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content("{\"question\":\"test\"}"))
        .andExpect(status().isUnauthorized());
    mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
  }

  @Test
  void sizesTheConnectionPoolForParallelRetrievalAndIndexing() {
    assertThat(dataSource).isInstanceOf(HikariDataSource.class);
    assertThat(((HikariDataSource) dataSource).getMaximumPoolSize()).isEqualTo(20);
  }

  @Test
  void preservesUsageContextInsideApplicationSpan() {
    UsageContext usage = new UsageContext(UUID.randomUUID(), "usage-integration");
    try (var ignored = usage.makeCurrent()) {
      assertThat(UsageContext.current()).isEqualTo(usage);
      traceOperations.span("usage.integration", () ->
          assertThat(UsageContext.current()).isEqualTo(usage));
    }
    assertThat(UsageContext.current()).isNull();
  }

  @Test
  void carriesAuthorizedUsageContextFromRequestIntoAsyncScreeningAndLedger() throws Exception {
    UUID run = UUID.randomUUID();
    String suite = "usage-integration";
    AtomicReference<UsageContext> serviceContext = new AtomicReference<>();
    org.mockito.Mockito.doAnswer(invocation -> {
      serviceContext.set(UsageContext.current());
      return invocation.callRealMethod();
    }).when(indexingJobs).enqueueText(any(), any(), anyString(), any());
    when(screening.evaluate(anyString())).thenAnswer(invocation -> {
      UUID call = usageRecorder.start("chat", "synthetic-screening", false);
      usageRecorder.finish(call, true, 10L, 2L, null);
      return new DocumentRiskScreening.ScreeningResult(List.of());
    });

    String jobId = JsonPath.read(mvc.perform(asAdmin(post("/api/indexing-jobs")
            .servletPath("/api/indexing-jobs"))
            .header("X-Rag-Usage-Run", run.toString())
            .header("X-Rag-Usage-Suite", suite)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"source\":\"usage-test.txt\",\"text\":\"Synthetic screening content.\"}"))
        .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString(), "$.id");

    awaitJobStatus(jobId, "AWAITING_APPROVAL");
    assertThat(serviceContext.get()).isEqualTo(new UsageContext(run, suite));
    JdbcTemplate jdbc = new JdbcTemplate(dataSource);
    var job = jdbc.queryForMap("select usage_run_id, usage_suite from indexing_jobs where id = ?",
        UUID.fromString(jobId));
    assertThat(job.get("usage_run_id")).isEqualTo(run);
    assertThat(job.get("usage_suite")).isEqualTo(suite);
    assertThat(jdbc.queryForObject("""
        select count(*) from provider_usage_calls
         where run_id = ? and suite = ? and model = 'synthetic-screening' and outcome = 'success'
        """, Long.class, run, suite)).isEqualTo(1L);
  }

  @Test
  void attributesSynchronousAndStreamedQueriesWithoutLeakingToLaterRequests() throws Exception {
    UUID run = UUID.randomUUID();
    String suite = "usage-query-integration";
    org.mockito.Mockito.doAnswer(invocation -> {
      UUID call = usageRecorder.start("embeddings", "synthetic-query", false);
      usageRecorder.finish(call, true, 1L, 0L, null);
      return invocation.callRealMethod();
    }).when(retriever).retrieve(any());

    for (String endpoint : List.of("/api/query", "/api/query/stream")) {
      mvc.perform(asAdmin(post(endpoint).servletPath(endpoint))
              .header("X-Rag-Usage-Run", run.toString())
              .header("X-Rag-Usage-Suite", suite)
              .contentType(MediaType.APPLICATION_JSON)
              .content("{\"question\":\"Synthetic missing fact?\"}"))
          .andExpect(status().isOk());
    }
    mvc.perform(asUser(post("/api/query").servletPath("/api/query"))
            .header("X-Rag-Usage-Run", run.toString())
            .header("X-Rag-Usage-Suite", suite)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"Unauthorized attribution?\"}"))
        .andExpect(status().isForbidden());
    mvc.perform(asAdmin(post("/api/query").servletPath("/api/query"))
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"Uncorrelated synthetic fact?\"}"))
        .andExpect(status().isOk());

    JdbcTemplate jdbc = new JdbcTemplate(dataSource);
    assertThat(jdbc.queryForObject("""
        select count(*) from provider_usage_calls
         where run_id = ? and suite = ? and model = 'synthetic-query'
        """, Long.class, run, suite)).isEqualTo(2L);
    assertThat(jdbc.queryForObject("""
        select count(*) from provider_usage_calls
         where run_id is null and suite is null and model = 'synthetic-query'
        """, Long.class)).isEqualTo(1L);
    assertThat(UsageContext.current()).isNull();
  }

  @Test
  void reportsTheThreePipelineStages() throws Exception {
    mvc.perform(asUser(get("/api/pipeline-info")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.provider").value("Offline test mode"))
        .andExpect(jsonPath("$.stages[*].packageName").value(org.hamcrest.Matchers.contains(
            "com.begics.rag.preparation", "com.begics.rag.retrieval", "com.begics.rag.generation")));
  }

  @Test
  void indexesAnApprovedDocumentAndAnswersFromItWithSources() throws Exception {
    String source = "handbook-" + java.util.UUID.randomUUID() + ".txt";
    String text = "The quarterly maintenance window for the Zurich cluster starts on Sunday at 02:00.";

    for (String removedRoute : List.of("/api/documents", "/api/documents/s3")) {
      mvc.perform(asAdmin(post(removedRoute)).contentType(MediaType.APPLICATION_JSON)
              .content("{\"source\":\"" + source + "\",\"text\":\"" + text + "\"}"))
          .andExpect(result -> assertThat(result.getResponse().getStatus())
              .as("removed legacy ingestion route %s", removedRoute).isIn(404, 405));
    }
    mvc.perform(asUser(post("/api/indexing-jobs"))
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"source\":\"" + source + "\",\"text\":\"" + text + "\"}"))
        .andExpect(status().isForbidden());
    String jobId = JsonPath.read(mvc.perform(asAdmin(post("/api/indexing-jobs"))
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"source\":\"" + source + "\",\"text\":\"" + text + "\"}"))
        .andExpect(status().isAccepted())
        .andReturn().getResponse().getContentAsString(), "$.id");

    awaitJobStatus(jobId, "AWAITING_APPROVAL");
    mvc.perform(asUser(post("/api/query"))
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"When does the Zurich maintenance window start?\",\"source\":\""
                + source + "\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.sources").isEmpty());

    mvc.perform(asUser(post("/api/indexing-jobs/" + jobId + "/approve")))
        .andExpect(status().isAccepted());
    awaitJobStatus(jobId, "COMPLETED");
    assertThat(objects).isEmpty();

    mvc.perform(asUser(post("/api/query"))
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"When does the Zurich maintenance window start?\",\"source\":\""
                + source + "\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.containsString("Sunday at 02:00")))
        .andExpect(jsonPath("$.outcome").doesNotHaveJsonPath())
        .andExpect(jsonPath("$.sources[0].source").value(source));

    mvc.perform(asOtherUser(post("/api/query"))
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"When does the Zurich maintenance window start?\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.sources").isEmpty());
  }

  @Test
  void carriesApprovedPdfMetadataToWorkspaceStatisticsAndQuerySources() throws Exception {
    String workspaceId = JsonPath.read(mvc.perform(asUser(post("/api/workspaces"))
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"name\":\"PDF metadata integration\"}"))
        .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
    String key = "uploads/" + workspaceId + "/metadata-" + java.util.UUID.randomUUID() + ".pdf";
    byte[] pdf = "%PDF-synthetic".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    objects.put(key, pdf);
    String text = "## Alpine signal amber\n\n## Ocean signal violet";
    int second = text.indexOf("Ocean");
    var layout = new DocumentLayout(3, 2, 1, List.of(
        new DocumentLayout.PageSpan(3, 22, 1),
        new DocumentLayout.PageSpan(second, text.length(), 3)), DocumentLayout.textHash(text));
    when(parser.available()).thenReturn(true);
    when(parser.extractWithLayout(anyString(), anyString(), any(byte[].class)))
        .thenReturn(new DocumentParser.Result(text, layout));

    String jobId = JsonPath.read(mvc.perform(asUser(post("/api/indexing-jobs/s3"))
            .header("X-Workspace-ID", workspaceId).contentType(MediaType.APPLICATION_JSON)
            .content("{\"key\":\"" + key + "\"}"))
        .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString(), "$.id");
    awaitJobStatus(jobId, "AWAITING_APPROVAL", workspaceId);
    mvc.perform(asUser(post("/api/indexing-jobs/" + jobId + "/approve"))
            .header("X-Workspace-ID", workspaceId)).andExpect(status().isAccepted());
    awaitJobStatus(jobId, "COMPLETED", workspaceId);
    String documentId = JsonPath.read(mvc.perform(asUser(get("/api/indexing-jobs/" + jobId))
            .header("X-Workspace-ID", workspaceId))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.indexedDocumentId");

    mvc.perform(asAdmin(get("/api/documents/" + documentId + "/statistics"))
            .header("X-Workspace-ID", workspaceId))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.characters").value(text.codePointCount(0, text.length())))
        .andExpect(jsonPath("$.letters").value(text.codePoints().filter(Character::isLetter).count()))
        .andExpect(jsonPath("$.words").value(6))
        .andExpect(jsonPath("$.physicalPages").value(3))
        .andExpect(jsonPath("$.detectedPictures").value(2))
        .andExpect(jsonPath("$.detectedTables").value(1));
    mvc.perform(asOtherUser(get("/api/documents/" + documentId + "/statistics")))
        .andExpect(status().isForbidden());

    String response = mvc.perform(asUser(post("/api/query")).header("X-Workspace-ID", workspaceId)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"What is the ocean signal?\",\"source\":\"" + key + "\"}"))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    List<Integer> pages = JsonPath.read(response, "$.sources[*].pageNumber");
    assertThat(pages).contains(3);
    List<Integer> pageCounts = JsonPath.read(response, "$.sources[*].statistics.physicalPages");
    assertThat(pageCounts).isNotEmpty().allMatch(count -> count == 3);
  }

  @Test
  void carriesPresentationSlideCountThroughApprovalToStatisticsAndSources() throws Exception {
    String workspaceId = JsonPath.read(mvc.perform(asUser(post("/api/workspaces"))
            .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Presentation metadata integration\"}"))
        .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
    String key = "uploads/" + workspaceId + "/slides-" + java.util.UUID.randomUUID() + ".pptx";
    objects.put(key, new byte[] {1, 2, 3});
    String text = "Alpine signal amber\n\nOcean signal violet";
    when(parser.available()).thenReturn(true);
    when(parser.extractWithLayout(anyString(), anyString(), any(byte[].class)))
        .thenReturn(new DocumentParser.Result(text, new DocumentLayout(null, 0, 0, List.of(), null, 3)));

    String jobId = JsonPath.read(mvc.perform(asUser(post("/api/indexing-jobs/s3"))
            .header("X-Workspace-ID", workspaceId).contentType(MediaType.APPLICATION_JSON)
            .content("{\"key\":\"" + key + "\"}"))
        .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString(), "$.id");
    awaitJobStatus(jobId, "AWAITING_APPROVAL", workspaceId);
    mvc.perform(asUser(post("/api/indexing-jobs/" + jobId + "/approve"))
            .header("X-Workspace-ID", workspaceId)).andExpect(status().isAccepted());
    awaitJobStatus(jobId, "COMPLETED", workspaceId);
    String documentId = JsonPath.read(mvc.perform(asUser(get("/api/indexing-jobs/" + jobId))
            .header("X-Workspace-ID", workspaceId))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.indexedDocumentId");

    mvc.perform(asAdmin(get("/api/documents/" + documentId + "/statistics"))
            .header("X-Workspace-ID", workspaceId))
        .andExpect(status().isOk()).andExpect(jsonPath("$.slideCount").value(3))
        .andExpect(jsonPath("$.physicalPages").isEmpty());
    String response = mvc.perform(asUser(post("/api/query")).header("X-Workspace-ID", workspaceId)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"What is the ocean signal?\",\"source\":\"" + key + "\"}"))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    List<Integer> slideCounts = JsonPath.read(response, "$.sources[*].statistics.slideCount");
    assertThat(slideCounts).isNotEmpty().allMatch(count -> count == 3);
  }

  private void awaitJobStatus(String jobId, String expected) {
    awaitJobStatus(jobId, expected, null);
  }

  private void awaitJobStatus(String jobId, String expected, String workspaceId) {
    Awaitility.await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(200)).untilAsserted(() ->
        mvc.perform(asUser(get("/api/indexing-jobs/" + jobId)).headers(
                headers -> { if (workspaceId != null) headers.set("X-Workspace-ID", workspaceId); }))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value(expected)));
  }

  private MockHttpServletRequestBuilder asUser(MockHttpServletRequestBuilder request) {
    return as(request, "pipeline-user");
  }

  private MockHttpServletRequestBuilder asOtherUser(MockHttpServletRequestBuilder request) {
    return as(request, "other-user");
  }

  private MockHttpServletRequestBuilder asAdmin(MockHttpServletRequestBuilder request) {
    return request.with(csrf()).with(oidcLogin()
        .clientRegistration(clientRegistrations.findByRegistrationId("keycloak"))
        .idToken(token -> token.subject("pipeline-user"))
        .authorities(new SimpleGrantedAuthority("ROLE_ADMIN"),
            new SimpleGrantedAuthority("ROLE_FULL_ACCESS")));
  }

  private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, String subject) {
    return request.with(csrf()).with(oidcLogin()
        .clientRegistration(clientRegistrations.findByRegistrationId("keycloak"))
        .idToken(token -> token.subject(subject)));
  }
}

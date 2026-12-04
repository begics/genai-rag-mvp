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
import com.jayway.jsonpath.JsonPath;
import com.zaxxer.hikari.HikariDataSource;
import java.io.ByteArrayInputStream;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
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
  @MockitoBean
  private S3Client s3;
  @MockitoBean
  private DocumentRiskScreening screening;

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
  void reportsTheThreePipelineStages() throws Exception {
    mvc.perform(asUser(get("/api/pipeline-info")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.provider").value("Offline demo mode"))
        .andExpect(jsonPath("$.stages[*].packageName").value(org.hamcrest.Matchers.contains(
            "com.begics.rag.preparation", "com.begics.rag.retrieval", "com.begics.rag.generation")));
  }

  @Test
  void indexesAnApprovedDocumentAndAnswersFromItWithSources() throws Exception {
    String source = "handbook-" + java.util.UUID.randomUUID() + ".txt";
    String text = "The quarterly maintenance window for the Zurich cluster starts on Sunday at 02:00.";

    for (String removedRoute : List.of("/api/documents", "/api/documents/s3")) {
      mvc.perform(asUser(post(removedRoute)).contentType(MediaType.APPLICATION_JSON)
              .content("{\"source\":\"" + source + "\",\"text\":\"" + text + "\"}"))
          .andExpect(result -> assertThat(result.getResponse().getStatus())
              .as("removed legacy ingestion route %s", removedRoute).isIn(404, 405));
    }
    String jobId = JsonPath.read(mvc.perform(asUser(post("/api/indexing-jobs"))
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

  private void awaitJobStatus(String jobId, String expected) {
    Awaitility.await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(200)).untilAsserted(() ->
        mvc.perform(asUser(get("/api/indexing-jobs/" + jobId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value(expected)));
  }

  private MockHttpServletRequestBuilder asUser(MockHttpServletRequestBuilder request) {
    return as(request, "pipeline-user");
  }

  private MockHttpServletRequestBuilder asOtherUser(MockHttpServletRequestBuilder request) {
    return as(request, "other-user");
  }

  private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, String subject) {
    return request.with(csrf()).with(oidcLogin()
        .clientRegistration(clientRegistrations.findByRegistrationId("keycloak"))
        .idToken(token -> token.subject(subject)));
  }
}

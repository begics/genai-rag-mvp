package com.begics.rag.operating;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class OperatingModeFilterTest {
  @Test
  void normalAndWarnServeEverything() {
    for (OperatingMode mode : new OperatingMode[] {OperatingMode.NORMAL, OperatingMode.WARN}) {
      assertThat(OperatingModeFilter.refused(mode, "POST", "/api/uploads")).isFalse();
      assertThat(OperatingModeFilter.refused(mode, "POST", "/api/query")).isFalse();
    }
  }

  @Test
  void readOnlyRefusesContentChangesButAnswersQuestions() {
    var mode = OperatingMode.READ_ONLY;
    for (String path : new String[] {"/api/uploads", "/api/uploads/batch", "/api/uploads/arxiv", "/api/indexing-jobs/s3",
        "/api/indexing-jobs/x/approve", "/api/catalog/search/stream", "/api/documents/reindex-embeddings",
        "/api/self-improvement/cycle"}) {
      assertThat(OperatingModeFilter.refused(mode, "POST", path)).as(path).isTrue();
    }
    assertThat(OperatingModeFilter.refused(mode, "DELETE", "/api/uploads")).isTrue();
    assertThat(OperatingModeFilter.refused(mode, "POST", "/api/query/stream")).isFalse();
    assertThat(OperatingModeFilter.refused(mode, "POST", "/api/mcp")).isFalse();
  }

  @Test
  void suspendedRefusesEveryChangeExceptAdminCsrfAndFeedback() {
    var mode = OperatingMode.SUSPENDED;
    assertThat(OperatingModeFilter.refused(mode, "POST", "/api/query")).isTrue();
    assertThat(OperatingModeFilter.refused(mode, "POST", "/api/agent/query/stream")).isTrue();
    assertThat(OperatingModeFilter.refused(mode, "POST", "/api/mcp")).isTrue();
    assertThat(OperatingModeFilter.refused(mode, "POST", "/api/workspaces")).isTrue();
    assertThat(OperatingModeFilter.refused(mode, "PUT", "/api/ops/operating-mode")).isFalse();
    assertThat(OperatingModeFilter.refused(mode, "POST", "/api/csrf")).isFalse();
    assertThat(OperatingModeFilter.refused(mode, "POST", "/api/feedback")).isFalse();
    assertThat(OperatingModeFilter.refused(mode, "GET", "/api/documents")).isFalse();
    assertThat(OperatingModeFilter.refused(mode, "POST", "/login")).isFalse();
  }

  @Test
  void aRefusedRequestGetsA503WithTheOperatorsReason() throws Exception {
    OperatingModeStore store = mock(OperatingModeStore.class);
    when(store.current()).thenReturn(new OperatingModeStore.State(OperatingMode.SUSPENDED,
        "Provider \"incident\" under review", "admin", Instant.EPOCH));
    var response = new MockHttpServletResponse();
    var chain = new MockFilterChain();

    new OperatingModeFilter(store).doFilter(new MockHttpServletRequest("POST", "/api/query"), response, chain);

    assertThat(response.getStatus()).isEqualTo(503);
    assertThat(response.getHeader("Retry-After")).isEqualTo("300");
    assertThat(chain.getRequest()).isNull();
    var body = new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.getContentAsString());
    assertThat(body.path("code").asText()).isEqualTo("OPERATING_MODE_SUSPENDED");
    assertThat(body.path("message").asText()).contains("suspended").endsWith("Reason: Provider \"incident\" under review");
  }

  @Test
  void aServedRequestPassesThrough() throws Exception {
    OperatingModeStore store = mock(OperatingModeStore.class);
    when(store.current()).thenReturn(new OperatingModeStore.State(OperatingMode.READ_ONLY, null, null, Instant.EPOCH));
    var chain = new MockFilterChain();

    new OperatingModeFilter(store).doFilter(new MockHttpServletRequest("POST", "/api/query"),
        new MockHttpServletResponse(), chain);

    assertThat(chain.getRequest()).isNotNull();
  }
}

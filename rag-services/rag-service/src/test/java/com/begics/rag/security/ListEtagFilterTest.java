package com.begics.rag.security;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.FilterChain;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class ListEtagFilterTest {
  private final ListEtagFilter filter = new ListEtagFilter();

  private static FilterChain answering(int status, String body) {
    return (request, response) -> {
      var http = (jakarta.servlet.http.HttpServletResponse) response;
      http.setStatus(status);
      http.setHeader("Cache-Control", "no-cache, no-store, max-age=0, must-revalidate");
      http.setContentType("application/json");
      response.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
    };
  }

  private MockHttpServletResponse call(String method, String path, String ifNoneMatch, FilterChain chain)
      throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest(method, path);
    if (ifNoneMatch != null) request.addHeader("If-None-Match", ifNoneMatch);
    MockHttpServletResponse response = new MockHttpServletResponse();
    filter.doFilter(request, response, chain);
    return response;
  }

  @Test
  void aListResponseGetsAnEtagAndStaysNoStore() throws Exception {
    MockHttpServletResponse response = call("GET", "/api/storage", null, answering(200, "{\"files\":[]}"));

    assertThat(response.getHeader("ETag")).isNotBlank();
    assertThat(response.getHeader("Cache-Control")).contains("no-store");
    assertThat(response.getContentAsString()).isEqualTo("{\"files\":[]}");
  }

  @Test
  void theSameBodyGivesTheSameEtagAndAnotherBodyAnotherOne() throws Exception {
    String first = call("GET", "/api/indexing-jobs", null, answering(200, "[1]")).getHeader("ETag");

    assertThat(call("GET", "/api/indexing-jobs", null, answering(200, "[1]")).getHeader("ETag")).isEqualTo(first);
    assertThat(call("GET", "/api/indexing-jobs", null, answering(200, "[2]")).getHeader("ETag")).isNotEqualTo(first);
  }

  @Test
  void aMatchingIfNoneMatchGetsNoBody() throws Exception {
    String etag = call("GET", "/api/documents", null, answering(200, "[1]")).getHeader("ETag");

    MockHttpServletResponse response = call("GET", "/api/documents", etag, answering(200, "[1]"));

    assertThat(response.getStatus()).isEqualTo(304);
    assertThat(response.getContentAsString()).isEmpty();
    assertThat(response.getHeader("ETag")).isEqualTo(etag);
    assertThat(response.getHeader("Cache-Control")).contains("no-store");
  }

  @Test
  void aWeakenedEtagFromAProxyStillMatches() throws Exception {
    String etag = call("GET", "/api/documents", null, answering(200, "[1]")).getHeader("ETag");

    assertThat(call("GET", "/api/documents", "W/" + etag, answering(200, "[1]")).getStatus()).isEqualTo(304);
  }

  @Test
  void aChangedListIsSentInFullEvenWithAnOldEtag() throws Exception {
    String old = call("GET", "/api/storage", null, answering(200, "[1]")).getHeader("ETag");

    MockHttpServletResponse response = call("GET", "/api/storage", old, answering(200, "[1,2]"));

    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(response.getContentAsString()).isEqualTo("[1,2]");
  }

  @Test
  void otherEndpointsAndMethodsAreLeftAlone() throws Exception {
    assertThat(call("GET", "/api/indexing-jobs/abc", null, answering(200, "{}")).getHeader("ETag")).isNull();
    assertThat(call("GET", "/api/me", null, answering(200, "{}")).getHeader("ETag")).isNull();
    assertThat(call("POST", "/api/indexing-jobs", null, answering(200, "{}")).getHeader("ETag")).isNull();
  }

  @Test
  void failuresAreNeverGivenAnEtag() throws Exception {
    MockHttpServletResponse response = call("GET", "/api/storage", null, answering(503, "{\"status\":503}"));

    assertThat(response.getHeader("ETag")).isNull();
    assertThat(response.getStatus()).isEqualTo(503);
    assertThat(response.getContentAsString()).isEqualTo("{\"status\":503}");
  }
}

package com.begics.rag.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.begics.rag.failure.CapacityExceededException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

class ApiExceptionHandlerTest {
  private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new FailingController())
      .setControllerAdvice(new ApiExceptionHandler()).build();

  @RestController
  static class FailingController {
    @PostMapping("/api/failure")
    void fail(@RequestBody java.util.Map<String, String> request) {
      if ("limited".equals(request.get("kind"))) {
        var exception = new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Wait before retrying.") {
          @Override
          public org.springframework.http.HttpHeaders getHeaders() {
            var headers = new org.springframework.http.HttpHeaders();
            headers.set("Retry-After", "3");
            return headers;
          }
        };
        throw exception;
      }
      if ("unavailable".equals(request.get("kind"))) {
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "private-provider-token");
      }
      if ("busy".equals(request.get("kind"))) {
        throw new CapacityExceededException("The AI service is busy. Wait a moment, then try again.");
      }
      throw new IllegalStateException("jdbc:postgresql://private-host password=secret");
    }
  }

  @Test
  void providesSafeRecoveryAdviceForCapacityRejections() throws Exception {
    mvc.perform(post("/api/failure").contentType(MediaType.APPLICATION_JSON).content("{\"kind\":\"busy\"}"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.detail").value("The AI service is busy. Wait a moment, then try again."))
        .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"));
  }

  @Test
  void hidesUnexpectedInternalsAndReturnsCorrelatedProblem() throws Exception {
    var response = mvc.perform(post("/api/failure").contentType(MediaType.APPLICATION_JSON).content("{}"))
        .andExpect(status().isInternalServerError())
        .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
        .andExpect(jsonPath("$.errorId").isString())
        .andExpect(header().exists("X-Error-ID"))
        .andExpect(header().string("Cache-Control", "no-store")).andReturn().getResponse();
    assertThat(response.getContentAsString()).doesNotContain("private-host", "password", "secret");
  }

  @Test
  void retainsRateLimitStatusAndRetryAfterButSanitizesServiceErrors() throws Exception {
    mvc.perform(post("/api/failure").contentType(MediaType.APPLICATION_JSON).content("{\"kind\":\"limited\"}"))
        .andExpect(status().isTooManyRequests()).andExpect(header().string("Retry-After", "3"))
        .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
    var response = mvc.perform(post("/api/failure").contentType(MediaType.APPLICATION_JSON)
        .content("{\"kind\":\"unavailable\"}"))
        .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"))
        .andReturn().getResponse();
    assertThat(response.getContentAsString()).doesNotContain("private-provider-token");
  }

  @Test
  void malformedJsonIsActionableWithoutEchoingInput() throws Exception {
    var response = mvc.perform(post("/api/failure").contentType(MediaType.APPLICATION_JSON)
        .content("{private-secret")).andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_REQUEST")).andReturn().getResponse();
    assertThat(response.getContentAsString()).doesNotContain("private-secret");
  }
}

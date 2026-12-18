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

  record Named(@jakarta.validation.constraints.NotBlank String name) {}

  @RestController
  static class FailingController {
    @PostMapping("/api/validated")
    void validated(@jakarta.validation.Valid @RequestBody Named request) {}

    @org.springframework.web.bind.annotation.GetMapping("/api/sized")
    void sized(@org.springframework.web.bind.annotation.RequestParam @jakarta.validation.constraints.Size(max = 3)
        String query) {}

    @org.springframework.web.bind.annotation.GetMapping("/api/required")
    void required(@org.springframework.web.bind.annotation.RequestParam String key) {}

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
      if ("conflict".equals(request.get("kind"))) {
        throw new com.begics.rag.failure.ApprovalConflictException(
            "This job is not awaiting approval", "QUEUED", "alice");
      }
      if ("spoofing".equals(request.get("kind"))) {
        throw new com.begics.rag.failure.ApprovalConflictException("Conflict", "QUEUED", "alice") {
          @Override
          public java.util.Map<String, Object> problemProperties() {
            return java.util.Map.of("errorId", "spoofed", "code", "SPOOFED", "extra", "kept");
          }
        };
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
        .andExpect(jsonPath("$.message").value("The AI service is busy. Wait a moment, then try again."))
        .andExpect(header().string("Retry-After", "5"))
        .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"));
  }

  @Test
  void extrasCanNeverReplaceTheCodeOrTheErrorReference() throws Exception {
    mvc.perform(post("/api/failure").contentType(MediaType.APPLICATION_JSON).content("{\"kind\":\"spoofing\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CONFLICT"))
        .andExpect(jsonPath("$.errorId").value(org.hamcrest.Matchers.not("spoofed")))
        .andExpect(jsonPath("$.extra").value("kept"));
  }

  @Test
  void conflictExtrasAreAddedWithoutChangingStatusOrMessage() throws Exception {
    mvc.perform(post("/api/failure").contentType(MediaType.APPLICATION_JSON).content("{\"kind\":\"conflict\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.detail").value("This job is not awaiting approval"))
        .andExpect(jsonPath("$.code").value("CONFLICT"))
        .andExpect(jsonPath("$.currentStatus").value("QUEUED"))
        .andExpect(jsonPath("$.reviewedBy").value("alice"));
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
        .andExpect(header().doesNotExist("Retry-After"))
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

  @Test
  void validationFailuresNameTheFieldButNeverTheRejectedValue() throws Exception {
    var response = mvc.perform(post("/api/validated").contentType(MediaType.APPLICATION_JSON)
        .content("{\"name\":\"  \"}")).andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.detail").value("The request is invalid. Check the required fields and input limits."))
        .andExpect(jsonPath("$.errors[0].field").value("name"))
        .andExpect(jsonPath("$.errors[0].message").isString()).andReturn().getResponse();
    assertThat(response.getContentAsString()).doesNotContain("\"  \"");
  }

  @Test
  void missingParametersAreReportedByName() throws Exception {
    mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/required"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value("key"))
        .andExpect(jsonPath("$.errors[0].message").value("is required"));
  }

  @Test
  void parameterConstraintFailuresAreReportedByParameterName() throws Exception {
    mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/sized")
        .param("query", "far too long"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value("query"))
        .andExpect(jsonPath("$.errors[0].message").isString());
  }
}

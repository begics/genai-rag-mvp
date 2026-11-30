package com.begics.rag.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.rag.service.RagService;
import com.begics.rag.service.WorkspaceAccessService;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.http.ResponseEntity;

class RagControllerTest {
  private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
      new RagController(Mockito.mock(RagService.class), Mockito.mock(WorkspaceAccessService.class)))
      .setControllerAdvice(new ValidationAdvice()).build();

  @Test
  void rejectsBlankQueries() throws Exception {
    mvc.perform(post("/api/query").contentType(MediaType.APPLICATION_JSON)
        .content("{\"question\":\" \"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error").value("invalid request"));
  }

  @Test
  void rejectsOversizedQueries() throws Exception {
    String oversizedQuestion = "x".repeat(10_001);
    mvc.perform(post("/api/query").contentType(MediaType.APPLICATION_JSON)
        .content("{\"question\":\"" + oversizedQuestion + "\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error").value("invalid request"));
  }

  @RestControllerAdvice
  static class ValidationAdvice {
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<Map<String, String>> invalid() {
      return ResponseEntity.badRequest().body(Map.of("error", "invalid request"));
    }
  }
}

package com.begics.extractor.api;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.extractor.extraction.ExtractionResult;
import com.begics.extractor.extraction.ExtractionService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

@WebMvcTest(controllers = ExtractionController.class,
    properties = "app.extractor.api-token=test-token-0123456789-0123456789-abcdef")
class ExtractionControllerTest {
  private static final String AUTH = "Bearer test-token-0123456789-0123456789-abcdef";

  @Autowired private MockMvc mvc;
  @MockitoBean private ExtractionService service;

  @Test
  void returnsExtractionResult() throws Exception {
    when(service.extract("docs/a.pdf", true, null)).thenReturn(new ExtractionResult("docs/a.pdf", "extracted/docs/a.pdf.md", 2, "md"));

    mvc.perform(post("/api/extractions").header("Authorization", AUTH)
            .contentType(MediaType.APPLICATION_JSON).content("{\"key\":\"docs/a.pdf\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.outputKey").value("extracted/docs/a.pdf.md"))
        .andExpect(jsonPath("$.markdown").value("md"));
  }

  @Test
  void passesTheStoreFlagAndEtagThrough() throws Exception {
    when(service.extract("docs/a.pdf", false, "\"abc\""))
        .thenReturn(new ExtractionResult("docs/a.pdf", null, 2, "md"));

    mvc.perform(post("/api/extractions").header("Authorization", AUTH)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"key\":\"docs/a.pdf\",\"store\":false,\"etag\":\"\\\"abc\\\"\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.outputKey").doesNotExist())
        .andExpect(jsonPath("$.markdown").value("md"));
  }

  @Test
  void rejectsMissingOrWrongToken() throws Exception {
    mvc.perform(post("/api/extractions").contentType(MediaType.APPLICATION_JSON).content("{\"key\":\"a.pdf\"}"))
        .andExpect(status().isUnauthorized());
    mvc.perform(post("/api/extractions").header("Authorization", AUTH + "x")
            .contentType(MediaType.APPLICATION_JSON).content("{\"key\":\"a.pdf\"}"))
        .andExpect(status().isUnauthorized());
    verifyNoInteractions(service);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "/abs.pdf", "../a.pdf", "a/../b.pdf", "a/..", "a\\\\b.pdf"})
  void rejectsUnsafeKeys(String key) throws Exception {
    mvc.perform(post("/api/extractions").header("Authorization", AUTH)
            .contentType(MediaType.APPLICATION_JSON).content("{\"key\":\"" + key + "\"}"))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(service);
  }

  @Test
  void mapsServiceErrors() throws Exception {
    when(service.extract("a.pdf", true, null)).thenThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "down"));
    when(service.extract("b.pdf", true, null)).thenThrow(new IllegalArgumentException("bad"));

    mvc.perform(post("/api/extractions").header("Authorization", AUTH)
            .contentType(MediaType.APPLICATION_JSON).content("{\"key\":\"a.pdf\"}"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.detail").value("down"));
    mvc.perform(post("/api/extractions").header("Authorization", AUTH)
            .contentType(MediaType.APPLICATION_JSON).content("{\"key\":\"b.pdf\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.detail").value("bad"));
  }
}

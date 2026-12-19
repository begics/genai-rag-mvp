package com.begics.rag.security;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.rag.api.CatalogController;
import com.begics.rag.catalog.CatalogSearchService;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = CatalogController.class)
@Import(SecurityConfiguration.class)
@Tag("security")
class CatalogSecurityTest {
  @Autowired private MockMvc mvc;
  @MockitoBean private CatalogSearchService search;
  @MockitoBean @Qualifier("apiJwtDecoder") private JwtDecoder apiJwtDecoder;

  private static final String BODY = "{\"topic\":\"attention\"}";

  @Test
  void onlyFullAccessAccountsCanSearchCatalogs() throws Exception {
    mvc.perform(post("/api/catalog/search/stream").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(BODY))
        .andExpect(status().isUnauthorized());
    mvc.perform(post("/api/catalog/search/stream").with(oidcLogin()).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(BODY))
        .andExpect(status().isForbidden());
    verifyNoInteractions(search);

    when(search.search(any(), any(), any())).thenReturn(List.of());
    mvc.perform(post("/api/catalog/search/stream").with(oidcLogin().authorities(new SimpleGrantedAuthority("ROLE_FULL_ACCESS")))
            .with(csrf()).contentType(MediaType.APPLICATION_JSON).content(BODY))
        .andExpect(status().isOk());
  }

  @Test
  void aSearchWithoutTheCsrfTokenIsRefused() throws Exception {
    mvc.perform(post("/api/catalog/search/stream").with(oidcLogin().authorities(new SimpleGrantedAuthority("ROLE_FULL_ACCESS")))
            .contentType(MediaType.APPLICATION_JSON).content(BODY))
        .andExpect(status().isForbidden());
    verifyNoInteractions(search);
  }
}

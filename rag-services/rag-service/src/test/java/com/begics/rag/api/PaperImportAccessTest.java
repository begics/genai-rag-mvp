package com.begics.rag.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;

class PaperImportAccessTest {
  @Test
  void onlyFullAccessMayImportPapers() {
    assertThat(PaperImportAccess.allowed(new TestingAuthenticationToken("a", null, "ROLE_FULL_ACCESS"))).isTrue();
    assertThat(PaperImportAccess.allowed(new TestingAuthenticationToken("u", null, "ROLE_USER", "ROLE_ADMIN"))).isFalse();
    assertThat(PaperImportAccess.allowed(new TestingAuthenticationToken("x", null, List.of()))).isFalse();
    assertThat(PaperImportAccess.allowed(null)).isFalse();
  }
}

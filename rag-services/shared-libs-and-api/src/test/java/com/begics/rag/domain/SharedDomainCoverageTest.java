package com.begics.rag.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.List;
import org.junit.jupiter.api.Test;

class SharedDomainCoverageTest {
  @Test
  void hashesAndFormatsDeterministically() {
    assertThat(DocumentLayout.textHash("hello")).hasSize(64).matches("[0-9a-f]+");
    assertThat(IdempotencyKeys.hash(null)).isNull();
    assertThat(IdempotencyKeys.hash("visible-key")).isEqualTo(IdempotencyKeys.hash("visible-key"));
    assertThat(IdempotencyKeys.fingerprint(null, "a")).isNotEqualTo(IdempotencyKeys.fingerprint("b", "a"));
    assertThat(StorageLimits.formatBytes(999_999)).isEqualTo("1000 KB");
    assertThat(StorageLimits.formatBytes(1_500_000)).isEqualTo("1.5 MB");
    assertThat(StorageLimits.formatBytes(1_500_000_000)).isEqualTo("1.50 GB");
  }

  @Test
  void validatesIdempotencyKeys() {
    for (String invalid : List.of("", " ", "a b", "x".repeat(201), "line\nbreak")) {
      assertThatIllegalArgumentException().isThrownBy(() -> IdempotencyKeys.hash(invalid));
    }
    assertThat(IdempotencyKeys.hash("!")).hasSize(64);
  }

  @Test
  void recognizesOnlySupportedTranscriptionExtensions() {
    assertThat(TranscriptionFormats.supports("recording.MP4")).isTrue();
    assertThat(TranscriptionFormats.supports("recording.opus")).isTrue();
    assertThat(TranscriptionFormats.supports("recording.mov")).isFalse();
    assertThat(TranscriptionFormats.supports("no-extension")).isFalse();
  }

  @Test
  void validatesAndPreservesDocumentLayout() {
    String hash = DocumentLayout.textHash("page");
    DocumentLayout layout = new DocumentLayout(
        2, 1, 0, List.of(new DocumentLayout.PageSpan(0, 4, 1)), hash);

    assertThat(layout.physicalPages()).isEqualTo(2);
    assertThat(layout.pageSpans()).containsExactly(new DocumentLayout.PageSpan(0, 4, 1));
    assertThat(new DocumentLayout(1, 0, 0).pageSpans()).isEmpty();
    assertThat(new DocumentLayout(1, 0, 0, List.of(), hash, null).pageTextHash()).isEqualTo(hash);

    assertThatIllegalArgumentException().isThrownBy(() -> new DocumentLayout(0, 0, 0));
    assertThatIllegalArgumentException().isThrownBy(() -> new DocumentLayout(1, -1, 0));
    assertThatIllegalArgumentException().isThrownBy(() -> new DocumentLayout(1, 0, -1));
    assertThatIllegalArgumentException().isThrownBy(() -> new DocumentLayout(1, 0, 0, List.of(), null, 0));
    assertThatIllegalArgumentException().isThrownBy(
        () -> new DocumentLayout(1, 0, 0, List.of(new DocumentLayout.PageSpan(0, 1, 1)), null));
    assertThatIllegalArgumentException().isThrownBy(
        () -> new DocumentLayout(1, 0, 0, List.of(new DocumentLayout.PageSpan(1, 1, 1)), hash));
    assertThatIllegalArgumentException().isThrownBy(
        () -> new DocumentLayout(1, 0, 0, List.of(new DocumentLayout.PageSpan(0, 1, 2)), hash));
  }
}

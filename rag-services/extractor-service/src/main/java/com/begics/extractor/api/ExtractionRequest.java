package com.begics.extractor.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record ExtractionRequest(
    @NotBlank
    @Size(max = 1024)
    @Pattern(regexp = "^(?!/)(?!.*(^|/)\\.\\.(/|$))[^\\\\\\p{Cntrl}]+$",
        message = "must be a relative object key without '..' segments")
    String key,
    /** Whether to write the Markdown to the output prefix; defaults to true. */
    Boolean store,
    /** When set, extraction fails with 409 unless the stored object still has this ETag. */
    @Size(max = 256) String etag) {

  public boolean storeOutput() {
    return store == null || store;
  }
}

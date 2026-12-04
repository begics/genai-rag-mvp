package com.begics.extractor.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record ExtractionRequest(
    @NotBlank
    @Size(max = 1024)
    @Pattern(regexp = "^(?!/)(?!.*(^|/)\\.\\.(/|$))[^\\\\\\p{Cntrl}]+$",
        message = "must be a relative object key without '..' segments")
    String key) {}

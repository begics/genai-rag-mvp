package com.begics.extractor.api;

import com.begics.extractor.extraction.ExtractionResult;
import com.begics.extractor.extraction.ExtractionService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/extractions")
class ExtractionController {
  private final ExtractionService extractionService;

  ExtractionController(ExtractionService extractionService) {
    this.extractionService = extractionService;
  }

  @PostMapping
  ExtractionResult extract(@Valid @RequestBody ExtractionRequest request) {
    return extractionService.extract(request.key(), request.storeOutput(), request.etag());
  }
}

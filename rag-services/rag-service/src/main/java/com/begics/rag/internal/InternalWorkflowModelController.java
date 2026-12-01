package com.begics.rag.internal;

import com.begics.rag.contract.FileWorkflowModelApi;
import com.begics.rag.domain.InvoiceExtraction;
import com.begics.rag.domain.SpeechTranscription;
import com.begics.rag.model.DocumentRiskScreening;
import com.begics.rag.model.InvoiceExtractor;
import com.begics.rag.model.ScreeningResponseException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.client.RestClientResponseException;

@RestController
@ConditionalOnProperty(name = "app.internal-service.workflow-models-enabled", havingValue = "true")
@RequestMapping("/internal/workflow-models")
public class InternalWorkflowModelController {
  private static final org.slf4j.Logger logger =
      org.slf4j.LoggerFactory.getLogger(InternalWorkflowModelController.class);
  private final DocumentRiskScreening screening;
  private final SpeechTranscription transcription;
  private final InvoiceExtractor invoices;

  public InternalWorkflowModelController(
      DocumentRiskScreening screening, SpeechTranscription transcription, InvoiceExtractor invoices) {
    this.screening = screening;
    this.transcription = transcription;
    this.invoices = invoices;
  }

  @PostMapping("/screen")
  public DocumentRiskScreening.ScreeningResult screen(
      @RequestBody FileWorkflowModelApi.TextRequest request) {
    return screening.evaluate(request.text());
  }

  @ExceptionHandler(ScreeningResponseException.class)
  public ProblemDetail screeningResponseInvalid(ScreeningResponseException exception) {
    logger.warn("Document screening response rejected (invalid {})", exception.field());
    return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, exception.getMessage());
  }

  @ExceptionHandler(ResponseStatusException.class)
  public ProblemDetail workflowModelRequestFailed(ResponseStatusException exception) {
    logger.warn("Internal workflow model request failed (HTTP {}, cause {})",
        exception.getStatusCode().value(), safeFailureType(exception.getCause()));
    return ProblemDetail.forStatusAndDetail(
        exception.getStatusCode(), "Internal workflow model request failed");
  }

  private static String safeFailureType(Throwable cause) {
    for (Throwable current = cause; current != null; current = current.getCause()) {
      if (current instanceof RestClientResponseException response) {
        return current.getClass().getSimpleName() + " (HTTP " + response.getStatusCode().value() + ")";
      }
    }
    return cause == null ? "none" : cause.getClass().getSimpleName();
  }

  @GetMapping("/transcription/available")
  public FileWorkflowModelApi.AvailabilityResponse transcriptionAvailable() {
    return new FileWorkflowModelApi.AvailabilityResponse(transcription.available());
  }

  @PostMapping(value = "/transcription", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE,
      produces = MediaType.TEXT_PLAIN_VALUE)
  public String transcribe(
      @RequestParam String filename, @RequestBody byte[] content) {
    if (!transcription.supports(filename)) {
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.BAD_REQUEST, "Unsupported transcription file type");
    }
    return transcription.transcribe(filename, content);
  }

  @PostMapping("/invoice")
  public InvoiceExtraction extractInvoice(@RequestBody FileWorkflowModelApi.TextRequest request) {
    return invoices.extract(request.text());
  }
}

package com.begics.rag.api;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.rag.domain.InvoiceExtraction;
import com.begics.rag.domain.InvoiceField;
import com.begics.rag.model.InvoiceExtractor;
import com.begics.rag.preparation.IndexingJobService;
import com.begics.rag.document.InvoiceExtractionService;
import com.begics.rag.service.WorkspaceAccessService;
import com.begics.rag.storage.S3DocumentReader;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class InvoiceExtractionApiTest {
    private static final UUID WORKSPACE_ID = UUID.fromString("47cd16f1-b925-4fe9-98a5-9092863cf7cc");
    private static final String DOCUMENT_KEY = "uploads/" + WORKSPACE_ID + "/invoice.txt";
    private static final String DOCUMENT =
            "ACME GmbH invoice INV-123 issued 2026-03-01 due 2026-03-31 total CHF 120.50";
    private final S3DocumentReader documents = Mockito.mock(S3DocumentReader.class);
    private final WorkspaceAccessService workspaces = Mockito.mock(WorkspaceAccessService.class);
    private final InvoiceExtractor extractor = Mockito.mock(InvoiceExtractor.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new IndexingController(
            Mockito.mock(IndexingJobService.class),
            new InvoiceExtractionService(documents, extractor),
            workspaces)).build();

    @BeforeEach
    void setUp() {
        when(workspaces.resolve(Mockito.any(), Mockito.any())).thenReturn(WORKSPACE_ID);
        when(documents.read(DOCUMENT_KEY)).thenReturn(DOCUMENT);
        when(extractor.extract(DOCUMENT)).thenReturn(new InvoiceExtraction(
                new InvoiceField<>("ACME GmbH", "ACME GmbH"),
                new InvoiceField<>("INV-123", "INV-123"),
                new InvoiceField<>(java.time.LocalDate.parse("2026-03-01"), "2026-03-01"),
                new InvoiceField<>(java.time.LocalDate.parse("2026-03-31"), "2026-03-31"),
                new InvoiceField<>("CHF", "CHF 120.50"),
                new InvoiceField<>(new java.math.BigDecimal("120.50"), "CHF 120.50")));
    }

    @Test
    void extractsAndReturnsValidatedFieldsThroughTheHttpEndpoint() throws Exception {
        mvc.perform(post("/api/documents/extract-invoice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"key\":\"" + DOCUMENT_KEY + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.supplier.value").value("ACME GmbH"))
                .andExpect(jsonPath("$.invoiceNumber.value").value("INV-123"))
                .andExpect(jsonPath("$.invoiceDate.value").value("2026-03-01"))
                .andExpect(jsonPath("$.dueDate.value").value("2026-03-31"))
                .andExpect(jsonPath("$.currency.value").value("CHF"))
                .andExpect(jsonPath("$.total.value").value(120.50))
                .andExpect(jsonPath("$.total.evidence").value("CHF 120.50"));

        verify(documents).read(DOCUMENT_KEY);
        verify(extractor).extract(DOCUMENT);
    }

    @Test
    void returnsBadGatewayWhenProviderEvidenceFailsValidation() throws Exception {
        when(extractor.extract(DOCUMENT)).thenThrow(
                new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.BAD_GATEWAY, "Provider evidence failed validation"));

        mvc.perform(post("/api/documents/extract-invoice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"key\":\"" + DOCUMENT_KEY + "\"}"))
                .andExpect(status().isBadGateway());
    }
}

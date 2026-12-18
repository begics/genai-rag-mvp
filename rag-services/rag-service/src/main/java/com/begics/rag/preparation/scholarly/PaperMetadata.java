package com.begics.rag.preparation.scholarly;

import java.net.URI;

/** What a source says about a paper, and where its PDF is. */
public record PaperMetadata(String title, String authors, Integer publishedYear, String license,
                            String canonicalUrl, URI pdfUrl) {}

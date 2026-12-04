package com.begics.docling;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Import;

/** Registers the shared Docling client in every service that depends on this module. */
@AutoConfiguration
@Import(DoclingDocumentParser.class)
public class DoclingAutoConfiguration {
}

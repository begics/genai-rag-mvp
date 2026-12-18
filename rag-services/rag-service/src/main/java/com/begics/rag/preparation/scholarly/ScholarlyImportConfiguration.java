package com.begics.rag.preparation.scholarly;

import com.begics.rag.failure.DocumentLimits;
import com.begics.rag.preparation.DocumentUploadService;
import com.begics.rag.store.ScholarlySourceStore;
import java.net.URI;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.databind.json.JsonMapper;

/**
 * Wires the paper import. It is off unless {@code rag.scholarly-import.enabled} is true, so a deployment makes no
 * calls to arXiv or Unpaywall unless the operator opts in.
 */
@Configuration(proxyBeanMethods = false)
public class ScholarlyImportConfiguration {
  @Bean(destroyMethod = "close")
  SafeHttpFetcher scholarlyHttpFetcher(
      @Value("${rag.scholarly-import.connect-timeout:5s}") Duration connectTimeout,
      @Value("${rag.scholarly-import.read-timeout:20s}") Duration readTimeout,
      @Value("${rag.scholarly-import.download-timeout:60s}") Duration downloadTimeout,
      @Value("${rag.scholarly-import.unpaywall-email:}") String contact) {
    String userAgent = "genai-rag-mvp-scholarly-import/1.0"
        + (contact == null || contact.isBlank() ? "" : " (mailto:" + contact.strip() + ")");
    return new SafeHttpFetcher(AddressPolicy.publicOnly(), true, connectTimeout, readTimeout, downloadTimeout,
        userAgent);
  }

  @Bean
  LicensePolicy scholarlyLicensePolicy(
      @Value("${rag.scholarly-import.allowed-licenses:" + LicensePolicy.DEFAULT_ALLOWED + "}") String allowed) {
    return new LicensePolicy(allowed);
  }

  @Bean
  ScholarlyImportService scholarlyImportService(
      @Value("${rag.scholarly-import.enabled:false}") boolean enabled,
      @Value("${rag.scholarly-import.arxiv-oai-url:https://oaipmh.arxiv.org/oai}") URI arxivOai,
      @Value("${rag.scholarly-import.arxiv-pdf-url:https://arxiv.org/pdf}") URI arxivPdf,
      @Value("${rag.scholarly-import.arxiv-request-interval:3s}") Duration arxivInterval,
      @Value("${rag.scholarly-import.unpaywall-url:https://api.unpaywall.org/v2}") URI unpaywallBase,
      @Value("${rag.scholarly-import.unpaywall-email:}") String unpaywallEmail,
      SafeHttpFetcher scholarlyHttpFetcher, LicensePolicy scholarlyLicensePolicy, ScholarlySourceStore sources,
      DocumentUploadService uploads, TransactionOperations transactions, DocumentLimits limits) {
    var arxiv = new ArxivClient(scholarlyHttpFetcher, arxivOai, arxivPdf, arxivInterval, Duration.ofSeconds(15));
    var unpaywall = new UnpaywallClient(scholarlyHttpFetcher, unpaywallBase, unpaywallEmail, scholarlyLicensePolicy,
        JsonMapper.builder().build());
    return new ScholarlyImportService(enabled, arxiv, unpaywall, scholarlyHttpFetcher, scholarlyLicensePolicy,
        sources, uploads, transactions, limits);
  }
}

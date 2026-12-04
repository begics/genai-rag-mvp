package com.begics.extractor;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.domain.DocumentParser;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import software.amazon.awssdk.services.s3.S3Client;

@SpringBootTest(properties = {
    "app.extractor.api-token=0123456789abcdef0123456789abcdef",
    "app.s3.access-key=test-access",
    "app.s3.secret-key=test-secret",
    "app.docling.base-url=http://localhost:5001"})
class ExtractorApplicationTest {
  @Autowired private S3Client s3;
  @Autowired private DocumentParser parser;

  @Test
  void contextWiresStorageAndDocling() {
    assertThat(s3).isNotNull();
    assertThat(parser).isNotNull();
  }
}

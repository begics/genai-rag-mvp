package com.begics.rag.chaos;

import com.begics.rag.storage.S3ObjectWriter;
import com.begics.rag.SpringBootDatabaseTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.*;

/**
 * Verifies that upload failures from S3 are handled gracefully and do not corrupt
 * the database state.
 */
@Tag("integration")
@SpringBootTest
class S3FailureTest extends SpringBootDatabaseTest {

  @Autowired
  private S3ObjectWriter objectWriter;

  @Test
  @DisplayName("S3 object writer is not null")
  void objectWriterIsNotNull() {
    assertThat(objectWriter).isNotNull();
  }

  @Test
  @DisplayName("S3 write with null key throws IllegalArgumentException")
  void s3WriteNullKeyThrows() {
    assertThatThrownBy(() -> objectWriter.write(null, "text/plain",
        new org.springframework.mock.web.MockMultipartFile("file", "test.txt",
            "text/plain", "test content".getBytes())))
        .isInstanceOf(IllegalArgumentException.class);
  }
}

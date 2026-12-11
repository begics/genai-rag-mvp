package com.begics.adkrag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.google.adk.models.BaseLlm;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class InfomaniakAdkModelTest {
  @Test
  void createsAnAdkModelForTheConfiguredInfomaniakModel() {
    BaseLlm model = InfomaniakAdkModel.create("test-key", "12345", "google/gemma-4-31B-it");

    assertEquals("google/gemma-4-31B-it", model.model());
  }

  @Test
  void rejectsAnInvalidProductId() {
    assertThrows(IllegalArgumentException.class,
        () -> InfomaniakAdkModel.create("test-key", "0", "google/gemma-4-31B-it"));
  }

  @Test
  void rejectsMissingApiKey() {
    assertThrows(IllegalArgumentException.class,
        () -> InfomaniakAdkModel.create(" ", "12345", "google/gemma-4-31B-it"));
  }

  @Test
  void rejectsNonPositiveRequestTimeout() {
    assertThrows(IllegalArgumentException.class,
        () -> InfomaniakAdkModel.create(
            "test-key", "12345", "google/gemma-4-31B-it", Duration.ZERO, 1));
  }
}
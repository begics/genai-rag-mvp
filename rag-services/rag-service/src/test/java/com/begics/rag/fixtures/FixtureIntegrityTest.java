package com.begics.rag.fixtures;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Iterator;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies that test fixtures listed in tests/fixtures/manifest.json exist and
 * their SHA-256 hashes match the recorded values. Fails on any mismatch to detect
 * accidental modification of test documents.
 */
class FixtureIntegrityTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Path MANIFEST = findManifest();

  static Path findManifest() {
    // When running from project root: tests/fixtures/manifest.json
    Path candidate = Path.of("tests/fixtures/manifest.json");
    if (Files.isRegularFile(candidate)) return candidate;
    // When running from a submodule (one level up): ../tests/fixtures/manifest.json
    candidate = Path.of("../tests/fixtures/manifest.json");
    if (Files.isRegularFile(candidate)) return candidate;
    // When running from rag-services/rag-service (two levels up): ../../tests/fixtures/manifest.json
    candidate = Path.of("../../tests/fixtures/manifest.json");
    if (Files.isRegularFile(candidate)) return candidate;
    return Path.of("tests/fixtures/manifest.json");
  }

  @Test
  void allFixturesExistAndMatchHashes() throws Exception {
    assertTrue(Files.isDirectory(MANIFEST.getParent()),
        "Fixture manifest directory must exist: " + MANIFEST.getParent());
    assertTrue(Files.isRegularFile(MANIFEST),
        "Fixture manifest must exist: " + MANIFEST);

    JsonNode manifest;
    try (var input = Files.newInputStream(MANIFEST)) {
      manifest = MAPPER.readTree(input);
    }

    JsonNode fixtures = manifest.get("fixtures");
    assertNotNull(fixtures, "manifest must contain 'fixtures' array");
    assertTrue(fixtures.isArray(), "'fixtures' must be an array");
    assertTrue(fixtures.size() > 0, "at least one fixture must be listed");

    int failures = 0;
    for (JsonNode fixture : fixtures) {
      String path = fixture.get("path").asText();
      String expectedHash = fixture.has("sha256") ? fixture.get("sha256").asText() : null;

      Path projectRoot = MANIFEST.toAbsolutePath().normalize().getParent().getParent().getParent();
      Path fixturePath = projectRoot.resolve(path);
      if (!Files.isRegularFile(fixturePath)) {
        System.err.println("MISSING fixture: " + path);
        failures++;
        continue;
      }

      if (expectedHash == null || expectedHash.isBlank()) {
        // Unhashed fixture: record a warning but don't fail
        System.err.println("UNHASHED fixture (no expected hash): " + path);
        continue;
      }

      String actualHash = sha256(fixturePath);
      if (!expectedHash.equals(actualHash)) {
        System.err.println("HASH MISMATCH: " + path
            + " expected=" + expectedHash
            + " actual=" + actualHash);
        failures++;
      }
    }

    assertEquals(0, failures, "All fixture hashes must match manifest");
  }

  private static String sha256(Path file) throws IOException {
    MessageDigest digest;
    try {
      digest = MessageDigest.getInstance("SHA-256");
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 not available", e);
    }
    byte[] buffer = new byte[8192];
    try (var input = Files.newInputStream(file)) {
      int read;
      while ((read = input.read(buffer)) != -1) {
        digest.update(buffer, 0, read);
      }
    }
    byte[] hash = digest.digest();
    StringBuilder hex = new StringBuilder(hash.length * 2);
    for (byte b : hash) {
      hex.append(String.format("%02x", b));
    }
    return hex.toString();
  }
}

package com.begics.rag.catalog;

import com.begics.rag.preparation.scholarly.SafeHttpFetcher;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Reads catalog responses through the hardened fetcher (https only, public addresses only, size cap). Some catalogs
 * compress their answers whether or not they were asked to; gzip is detected by its magic bytes.
 */
class CatalogHttp {
  static final long MAX_BYTES = 2_097_152;

  private final SafeHttpFetcher fetcher;
  private final ObjectMapper json;

  CatalogHttp(SafeHttpFetcher fetcher, ObjectMapper json) {
    this.fetcher = fetcher;
    this.json = json;
  }

  JsonNode json(URI uri) {
    return json(uri, Map.of());
  }

  /** {@code headers} go only to the catalog's own host, never to a redirect elsewhere. */
  JsonNode json(URI uri, Map<String, String> headers) {
    return json(uri, "application/json", headers);
  }

  JsonNode json(URI uri, String accept, Map<String, String> headers) {
    return json.readTree(bytes(uri, accept, headers));
  }

  byte[] xml(URI uri) {
    return bytes(uri, "application/atom+xml, application/xml, text/xml");
  }

  String html(URI uri) {
    return new String(bytes(uri, "text/html, application/xhtml+xml"), StandardCharsets.UTF_8);
  }

  byte[] bytes(URI uri, String accept) {
    return bytes(uri, accept, Map.of());
  }

  byte[] bytes(URI uri, String accept, Map<String, String> headers) {
    var body = new ByteArrayOutputStream();
    var response = fetcher.get(uri, accept, headers, MAX_BYTES, body);
    if (response.status() != 200) {
      throw new CatalogUnavailableException("answered with status " + response.status());
    }
    return gunzip(body.toByteArray());
  }

  static byte[] gunzip(byte[] data) {
    if (data.length < 2 || (data[0] & 0xff) != 0x1f || (data[1] & 0xff) != 0x8b) return data;
    try (var input = new GZIPInputStream(new ByteArrayInputStream(data))) {
      return input.readNBytes((int) MAX_BYTES);
    } catch (IOException failure) {
      throw new CatalogUnavailableException("sent a damaged compressed answer");
    }
  }

  static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  /** A catalog that could not be read; the message is safe to show. */
  static final class CatalogUnavailableException extends RuntimeException {
    CatalogUnavailableException(String message) {
      super(message);
    }
  }
}

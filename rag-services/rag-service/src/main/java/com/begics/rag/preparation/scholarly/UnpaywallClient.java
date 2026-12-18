package com.begics.rag.preparation.scholarly;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Resolves a DOI to an open-access PDF through Unpaywall, which requires a contact email on every request. Only a
 * location that has a PDF link and a licence the {@link LicensePolicy} allows is used.
 */
public class UnpaywallClient {
  private static final int MAX_METADATA_BYTES = 1_048_576;

  private final SafeHttpFetcher fetcher;
  private final URI base;
  private final String email;
  private final LicensePolicy licenses;
  private final ObjectMapper json;

  public UnpaywallClient(SafeHttpFetcher fetcher, URI base, String email, LicensePolicy licenses, ObjectMapper json) {
    this.fetcher = fetcher;
    this.base = base;
    this.email = email == null ? "" : email.strip();
    this.licenses = licenses;
    this.json = json;
  }

  /** Unpaywall refuses requests without a contact email, so DOI import is available only with one. */
  public boolean configured() {
    return !email.isEmpty();
  }

  public PaperMetadata metadata(String doi) {
    if (!configured()) {
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
          "DOI import needs a contact email for Unpaywall; ask the operator to set RAG_SCHOLARLY_IMPORT_UNPAYWALL_EMAIL");
    }
    URI uri = URI.create(base + "/" + encodePath(doi) + "?email=" + URLEncoder.encode(email, StandardCharsets.UTF_8));
    var body = new ByteArrayOutputStream();
    var response = fetcher.get(uri, "application/json", MAX_METADATA_BYTES, body);
    if (response.status() == 404) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unpaywall does not know the DOI " + doi);
    }
    if (response.status() == 429 || response.status() == 503) {
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Unpaywall is busy. Try again in a minute.");
    }
    if (response.status() != 200) {
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
          "Unpaywall answered with status " + response.status());
    }
    JsonNode record;
    try {
      record = json.readTree(body.toByteArray());
    } catch (JacksonException unreadable) {
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Unpaywall returned a response that could not be read");
    }
    if (!record.path("is_oa").asBoolean()) {
      throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT,
          "This paper is not open access, so it cannot be imported");
    }
    List<JsonNode> locations = new ArrayList<>();
    if (record.path("best_oa_location").isObject()) {
      locations.add(record.path("best_oa_location"));
    }
    record.path("oa_locations").forEach(locations::add);
    URI pdf = null;
    String license = null;
    String refusedLicense = null;
    boolean anyPdf = false;
    for (JsonNode location : locations) {
      URI candidate = uri(string(location.path("url_for_pdf")));
      if (candidate == null) {
        continue;
      }
      anyPdf = true;
      String reported = string(location.path("license"));
      if (licenses.allows(reported)) {
        pdf = candidate;
        license = reported;
        break;
      }
      if (refusedLicense == null) {
        refusedLicense = reported;
      }
    }
    if (!anyPdf) {
      throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT,
          "No open-access PDF is available for this DOI");
    }
    if (pdf == null) {
      throw ScholarlyErrors.licenseRefused(refusedLicense);
    }
    List<String> authors = new ArrayList<>();
    record.path("z_authors").forEach(author -> {
      String name = String.join(" ", nullToEmpty(string(author.path("given"))),
          nullToEmpty(string(author.path("family")))).strip();
      if (!name.isEmpty()) {
        authors.add(name);
      }
    });
    JsonNode year = record.path("year");
    String title = string(record.path("title"));
    return new PaperMetadata(
        title == null ? null : title.strip().replaceAll("\\s+", " "),
        authors.isEmpty() ? null : String.join("; ", authors),
        year.isInt() && year.asInt() >= 1000 && year.asInt() <= 9999 ? year.asInt() : null,
        license,
        "https://doi.org/" + doi,
        pdf);
  }

  private static String string(JsonNode node) {
    return node != null && node.isTextual() && !node.stringValue().isBlank() ? node.stringValue() : null;
  }

  private static String nullToEmpty(String value) {
    return value == null ? "" : value;
  }

  private static URI uri(String value) {
    if (value == null) {
      return null;
    }
    try {
      URI parsed = new URI(value.strip());
      return parsed.isAbsolute() ? parsed : null;
    } catch (java.net.URISyntaxException invalid) {
      return null;
    }
  }

  /** Percent-encodes a DOI for use as a path, keeping the slashes that Unpaywall expects. */
  static String encodePath(String doi) {
    StringBuilder encoded = new StringBuilder();
    for (String segment : doi.split("/", -1)) {
      if (!encoded.isEmpty()) {
        encoded.append('/');
      }
      encoded.append(URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20"));
    }
    return encoded.toString();
  }
}

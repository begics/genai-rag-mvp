package com.begics.rag.api;

import com.begics.rag.catalog.CatalogEntry;
import com.begics.rag.catalog.CatalogQuery;
import com.begics.rag.catalog.CatalogRoute;
import com.begics.rag.catalog.CatalogSearchService;
import com.begics.rag.catalog.CatalogSource;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

/**
 * Catalog search for full-access accounts (the route is not in the signed-in lists of {@code ApiAccessPolicy}). The
 * answer is a stream of server-sent events: {@code results} and {@code failed} per catalog as soon as each answers,
 * then {@code done} with the merged, ranked list.
 */
@RestController
@RequestMapping("/api/catalog")
public class CatalogController {
  private final ObjectProvider<CatalogSearchService> search;
  private final ObjectMapper objectMapper;

  public CatalogController(ObjectProvider<CatalogSearchService> search, ObjectMapper objectMapper) {
    this.search = search;
    this.objectMapper = objectMapper;
  }

  public record CatalogSearchRequest(
      @Size(max = 300) String topic, @Size(max = 300) String author, Integer yearFrom, Integer yearTo,
      @Size(max = 500) String sources, Integer limit, Integer page, @Size(max = 2000) String siteUrl) {}

  public record CatalogResult(String source, String sourceLabel, boolean fullText, String id, String title,
                              List<String> authors, Integer year, String snippet, String url, String importKind,
                              String importId, List<String> alsoIn, double score) {
    static CatalogResult of(CatalogEntry entry) {
      return new CatalogResult(entry.source().name(), entry.source().label(), entry.source().fullText(), entry.id(),
          entry.title(), entry.authors(), entry.year(), entry.snippet(), entry.url(), entry.importKind().name(),
          entry.importId(), entry.alsoIn(), entry.score());
    }
  }

  @PostMapping("/search/stream")
  public void searchStream(@Valid @RequestBody CatalogSearchRequest request, HttpServletResponse response) {
    CatalogSearchService service = search.getIfAvailable();
    if (service == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Catalog search is not enabled");
    CatalogQuery query;
    List<CatalogSource> sources;
    CatalogRoute route = null;
    try {
      URI site = request.siteUrl() == null || request.siteUrl().isBlank() ? null : URI.create(request.siteUrl().strip());
      query = new CatalogQuery(request.topic(), request.author(), request.yearFrom(), request.yearTo(),
          request.limit() == null ? 4 : request.limit(), request.page() == null ? 1 : request.page(), site);
      if (site != null && (request.sources() == null || request.sources().isBlank())) {
        sources = List.of(CatalogSource.WEBPAGE);
      } else if ("auto".equalsIgnoreCase(String.valueOf(request.sources()).strip())) {
        route = CatalogRoute.of(query);
        sources = route.sources();
      } else {
        sources = CatalogSource.forChoice(request.sources());
      }
    } catch (IllegalArgumentException invalid) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, invalid.getMessage());
    }
    if (sources.contains(CatalogSource.WEBPAGE) && query.siteUrl() == null) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter the https address of the webpage");
    }
    if (query.combined().isEmpty() && !sources.equals(List.of(CatalogSource.WEBPAGE))) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a topic or an author");
    }
    Events events = new Events(response, objectMapper);
    List<CatalogEntry> ranked = service.search(sources, query, new CatalogSearchService.Listener() {
      @Override
      public void results(CatalogSource source, List<CatalogEntry> entries) {
        events.send("results", Map.of("source", source.name(), "sourceLabel", source.label(),
            "results", entries.stream().map(CatalogResult::of).toList()));
      }

      @Override
      public void failed(CatalogSource source, String reason) {
        events.send("failed", Map.of("source", source.name(), "sourceLabel", source.label(), "reason", reason));
      }
    });
    List<CatalogSource> offered = service.available();
    Map<String, Object> done = new java.util.LinkedHashMap<>();
    done.put("results", ranked.stream().map(CatalogResult::of).toList());
    done.put("asked", sources.stream().filter(offered::contains).map(CatalogSource::label).toList());
    if (route != null) done.put("route", route.label());
    events.send("done", done);
  }

  /** Server-sent events; a reader that left ends the writing quietly. */
  private static final class Events {
    private final HttpServletResponse response;
    private final ObjectMapper objectMapper;
    private boolean started;
    private boolean gone;

    Events(HttpServletResponse response, ObjectMapper objectMapper) {
      this.response = response;
      this.objectMapper = objectMapper;
    }

    synchronized void send(String event, Object data) {
      if (gone) return;
      try {
        if (!started) {
          response.setStatus(HttpServletResponse.SC_OK);
          response.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
          response.setCharacterEncoding(StandardCharsets.UTF_8.name());
          response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
          response.setHeader("X-Accel-Buffering", "no");
          started = true;
        }
        String frame = "event: " + event + "\ndata: " + objectMapper.writeValueAsString(data) + "\n\n";
        response.getOutputStream().write(frame.getBytes(StandardCharsets.UTF_8));
        response.flushBuffer();
      } catch (IOException disconnected) {
        gone = true;
      }
    }
  }
}

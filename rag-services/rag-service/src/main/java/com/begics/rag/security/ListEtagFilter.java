package com.begics.rag.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.InputStream;
import java.util.Set;
import org.springframework.http.HttpMethod;
import org.springframework.web.filter.ShallowEtagHeaderFilter;

/**
 * Lets the Files and Assistant pages poll the three list endpoints cheaply. The response gets an ETag, and a request
 * whose If-None-Match matches it is answered with 304 and no body, so an unchanged list is not sent again.
 *
 * <p>The responses stay {@code no-store}: the browser never keeps them in its cache. A client that wants the saving
 * sends If-None-Match itself, from the last body it holds in memory for that user and workspace. The ETag is a hash
 * of the body, so it can only match the same content.
 */
final class ListEtagFilter extends ShallowEtagHeaderFilter {
  private static final Set<String> PATHS = Set.of("/api/storage", "/api/indexing-jobs", "/api/documents");

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return !HttpMethod.GET.matches(request.getMethod()) || !PATHS.contains(request.getRequestURI());
  }

  /** Spring skips responses marked no-store; these stay no-store on purpose. */
  @Override
  protected boolean isEligibleForEtag(HttpServletRequest request, HttpServletResponse response, int status,
      InputStream body) {
    return status == HttpServletResponse.SC_OK && response.getHeader("ETag") == null;
  }
}

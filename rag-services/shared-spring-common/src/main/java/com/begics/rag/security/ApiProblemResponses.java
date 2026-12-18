package com.begics.rag.security;

import io.opentelemetry.api.trace.Span;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.access.BearerTokenAccessDeniedHandler;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.csrf.CsrfException;

/**
 * The 401 and 403 that the security chains answer before a controller runs, in the same shape as every other API
 * error: {@code status}, {@code code}, {@code detail}, {@code message}, {@code errorId} and, when a trace is active,
 * {@code traceId}. Statuses are the ones the chains already used; only the empty body is replaced.
 */
public final class ApiProblemResponses {
  private static final Logger log = LoggerFactory.getLogger(ApiProblemResponses.class);

  static final String SIGN_IN_AGAIN = "Your session has expired. Sign in again.";
  static final String NOT_PERMITTED = "You do not have permission for this action.";
  static final String CSRF_EXPIRED = "The page's security token has expired. Reload the page and try again.";

  /** Answers a request without a valid sign-in. */
  public static final AuthenticationEntryPoint AUTHENTICATION_REQUIRED = (request, response, exception) ->
      write(response, HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED", SIGN_IN_AGAIN);

  /** Answers a signed-in request that is not allowed, including a missing or stale CSRF token. */
  public static final AccessDeniedHandler ACCESS_DENIED = (request, response, exception) ->
      write(response, HttpStatus.FORBIDDEN, "ACCESS_DENIED",
          exception instanceof CsrfException ? CSRF_EXPIRED : NOT_PERMITTED);

  /**
   * For requests that carry a bearer token: the standard {@code WWW-Authenticate} challenge (with the reason a token
   * was rejected) first, then the same body as everywhere else.
   */
  public static final AuthenticationEntryPoint BEARER_AUTHENTICATION_REQUIRED = (request, response, exception) -> {
    new BearerTokenAuthenticationEntryPoint().commence(request, response, exception);
    AUTHENTICATION_REQUIRED.commence(request, response, exception);
  };

  /** The bearer-token counterpart of {@link #ACCESS_DENIED}. */
  public static final AccessDeniedHandler BEARER_ACCESS_DENIED = (request, response, exception) -> {
    new BearerTokenAccessDeniedHandler().handle(request, response, exception);
    ACCESS_DENIED.handle(request, response, exception);
  };

  private static void write(HttpServletResponse response, HttpStatus status, String code, String message)
      throws IOException {
    String errorId = UUID.randomUUID().toString();
    response.setStatus(status.value());
    response.setContentType("application/problem+json");
    response.setCharacterEncoding("UTF-8");
    response.setHeader("Cache-Control", "no-store");
    response.setHeader("X-Error-ID", errorId);
    log.warn("API failure reference={} status={} code={}", errorId, status.value(), code);
    // The text is fixed and needs no escaping, so no JSON mapper is involved.
    String trace = Span.current().getSpanContext().isValid()
        ? ",\"traceId\":\"" + Span.current().getSpanContext().getTraceId() + "\"" : "";
    response.getWriter().write("{\"status\":" + status.value() + ",\"code\":\"" + code + "\","
        + "\"detail\":\"" + message + "\",\"message\":\"" + message + "\","
        + "\"errorId\":\"" + errorId + "\"" + trace + "}");
  }

  private ApiProblemResponses() {}
}

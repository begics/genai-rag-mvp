package com.begics.rag.security;

/**
 * The /api routes that a signed-in user may call without the full-access role. Every other /api route needs
 * FULL_ACCESS. The gateway and the backend both authorize from these lists, so they cannot drift apart.
 *
 * <p>All of these are scoped to the caller's workspace or to the caller's own data by the controllers.
 */
public final class ApiAccessPolicy {
  private static final String[] GET = {
      "/api/me", "/api/operating-mode", "/api/pipeline-info", "/api/csrf", "/api/limits", "/api/workspaces", "/api/documents",
      "/api/storage", "/api/indexing-jobs", "/api/indexing-jobs/*", "/api/documents/*/content",
      "/api/documents/*/original", "/api/documents/*/statistics", "/api/query-diagnostics/*", "/api/feedback/summary"
  };
  private static final String[] POST = {
      "/api/workspaces", "/api/uploads", "/api/uploads/batch", "/api/indexing-jobs/s3",
      "/api/indexing-jobs/*/approve", "/api/indexing-jobs/*/reject", "/api/indexing-jobs/*/cancel",
      "/api/mcp", "/api/search", "/api/drafts/verify", "/api/query", "/api/query/stream", "/api/agent/query", "/api/agent/query/stream", "/api/feedback",
      "/api/query-diagnostics/*/follow-ups"
  };
  private static final String[] PUT = {"/api/documents/*/replaced-by"};
  private static final String[] DELETE = {"/api/uploads"};

  private ApiAccessPolicy() {}

  public static String[] authenticatedGet() {
    return GET.clone();
  }

  public static String[] authenticatedPost() {
    return POST.clone();
  }

  public static String[] authenticatedPut() {
    return PUT.clone();
  }

  public static String[] authenticatedDelete() {
    return DELETE.clone();
  }
}

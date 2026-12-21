package com.begics.rag.improvement;

import com.begics.rag.contract.ApiModels;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AnswerFeedbackService {
  private final JdbcTemplate jdbc;

  public AnswerFeedbackService(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Transactional
  public void save(ApiModels.AnswerFeedbackRequest request, UUID workspaceId, String subject) {
    if (request.diagnosticId() != null) {
      Long matches = jdbc.queryForObject("""
          select count(*) from query_diagnostics
           where id = ? and workspace_id = ? and created_at >= now() - interval '7 days'
             and detail->>'question' = ? and detail->'response'->>'answer' = ?
          """, Long.class, request.diagnosticId(), workspaceId, request.question(), request.answer());
      if (matches == null || matches != 1) {
        throw new org.springframework.web.server.ResponseStatusException(
            org.springframework.http.HttpStatus.BAD_REQUEST, "Answer diagnostics do not match this workspace and feedback");
      }
    }
    String sourceIds = request.sourceIds() == null || request.sourceIds().isEmpty()
        ? "[]"
        : "[\"" + request.sourceIds().stream()
            .map(id -> id.replace("\\", "\\\\").replace("\"", "\\\""))
            .reduce((left, right) -> left + "\",\"" + right)
            .orElse("")
            + "\"]";
    jdbc.update("""
        with saved_feedback as (
          insert into answer_feedback(
            workspace_id, subject, question, answer, helpful, comment, source_ids, diagnostic_id)
          values (?, ?, ?, ?, ?, ?, ?::jsonb, ?)
          returning id, workspace_id, helpful, diagnostic_id
        )
        insert into improvement_events(workspace_id, event_type, detail)
        select workspace_id, 'GOLDEN_CANDIDATE_CAPTURED',
               jsonb_strip_nulls(jsonb_build_object('feedbackId', id, 'status', 'REVIEW_REQUIRED',
                                  'reason', 'UNHELPFUL_FEEDBACK', 'diagnosticId', diagnostic_id,
                                  'traceId', (select trace_id from query_diagnostics
                                              where id = diagnostic_id)))
          from saved_feedback
         where not helpful
        """, workspaceId, subject, request.question(), request.answer(), request.helpful(),
        request.comment(), sourceIds, request.diagnosticId());
  }

  /**
   * Answers marked not helpful, as the cases of a draft golden set: questions only, with the reader's comment as the
   * rationale. Expected values and evidence are left for a person to fill in, so every case is marked for review.
   */
  public java.util.Map<String, Object> goldenDraft(UUID workspaceId, int limit) {
    int bounded = Math.min(200, Math.max(1, limit));
    List<java.util.Map<String, Object>> cases = jdbc.query("""
        select id, question, comment from answer_feedback
         where workspace_id = ? and not helpful
         order by created_at desc, id desc limit ?
        """, (rs, row) -> {
      String comment = rs.getString("comment");
      java.util.Map<String, Object> item = new java.util.LinkedHashMap<>();
      item.put("id", "feedback-" + rs.getLong("id"));
      item.put("category", "feedback");
      item.put("question", rs.getString("question"));
      item.put("required", List.of());
      item.put("negative", false);
      item.put("evidence", List.of());
      item.put("rationale", comment == null || comment.isBlank() ? "Marked not helpful." : "Marked not helpful: " + comment);
      item.put("needsReview", true);
      return item;
    }, workspaceId, bounded);
    java.util.Map<String, Object> draft = new java.util.LinkedHashMap<>();
    draft.put("version", 1);
    draft.put("datasetVersion", "feedback-draft");
    draft.put("description", "Draft from answers marked not helpful. Add documents, required values and evidence, "
        + "or drop a case, before using it as a golden set.");
    draft.put("documents", List.of());
    draft.put("cases", cases);
    return draft;
  }

  public ApiModels.AnswerFeedbackSummaryResponse summary(UUID workspaceId) {
    return jdbc.queryForObject("""
        select count(*) as total_responses,
               count(*) filter (where helpful) as helpful_responses,
               count(*) filter (where not helpful) as unhelpful_responses,
               coalesce(round(100.0 * count(*) filter (where helpful)
                   / nullif(count(*), 0), 1), 0) as helpful_rate_percent
          from answer_feedback
         where workspace_id = ?
        """, (rs, row) -> new ApiModels.AnswerFeedbackSummaryResponse(
        rs.getLong("total_responses"),
        rs.getLong("helpful_responses"),
        rs.getLong("unhelpful_responses"),
        rs.getDouble("helpful_rate_percent")), workspaceId);
  }
}

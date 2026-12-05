package com.begics.rag.improvement;

import com.begics.rag.contract.ApiModels;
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

package com.begics.rag.quality;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class QualityEvaluationStore {
  private static final long DAILY_SAMPLE_LOCK_ID = 0x52414751L;

  private final JdbcTemplate jdbc;
  private final NamedParameterJdbcTemplate namedJdbc;
  private final QualitySamplingPolicy sampling = new QualitySamplingPolicy();

  public QualityEvaluationStore(JdbcTemplate jdbc, NamedParameterJdbcTemplate namedJdbc) {
    this.jdbc = jdbc;
    this.namedJdbc = namedJdbc;
  }

  @Transactional
  public List<QualityEvaluationService.ClaimedEvaluation> claimBatch(
      List<UUID> workspaceIds, int samplePercent, int maxPerDay, int batchSize) {
    if (workspaceIds.isEmpty()) {
      return List.of();
    }
    jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) connection -> {
      try (var statement = connection.prepareStatement("select pg_advisory_xact_lock(?)")) {
        statement.setLong(1, DAILY_SAMPLE_LOCK_ID);
        statement.execute();
      }
      return null;
    });
    jdbc.update("""
        update rag_quality_evaluations set status = 'FAILED', evaluated_at = now()
         where status = 'PROCESSING' and sampled_at < now() - interval '10 minutes'
        """);
    Long sampledToday = jdbc.queryForObject("""
        select count(*) from rag_quality_evaluations
         where sampled_at >= date_trunc('day', now()) and status <> 'SKIPPED'
        """, Long.class);
    int remainingToday = Math.max(0, maxPerDay - (sampledToday == null ? 0 : sampledToday.intValue()));
    MapSqlParameterSource parameters = new MapSqlParameterSource()
        .addValue("workspaceIds", workspaceIds)
        .addValue("batchSize", batchSize);
    List<Candidate> candidates = namedJdbc.query("""
        select q.id, q.workspace_id,
               jsonb_build_object(
                 'question', q.detail->'question',
                 'context', q.detail->'context',
                 'response', jsonb_build_object(
                   'answer', q.detail->'response'->'answer',
                   'sources', coalesce((
                     select jsonb_agg(jsonb_build_object(
                         'documentId', source->'documentId', 'source', source->'source',
                         'chunk', source->'chunk', 'pageNumber', source->'pageNumber'))
                       from jsonb_array_elements(
                         coalesce(q.detail->'response'->'sources', '[]'::jsonb)) as src(source)
                   ), '[]'::jsonb)))::text as detail
          from query_diagnostics q
         where q.workspace_id in (:workspaceIds)
           and q.created_at >= now() - interval '7 days'
           and q.detail->>'verification' = 'ACCEPTED_NOT_PROOF_OF_CORRECTNESS'
           and nullif(q.detail->'response'->>'answer', '') is not null
           and not exists (
                 select 1 from rag_quality_evaluations e where e.diagnostic_id = q.id)
         order by q.created_at
         limit :batchSize
         for update of q skip locked
        """, parameters,
        (rs, row) -> new Candidate(rs.getObject("id", UUID.class),
            rs.getObject("workspace_id", UUID.class), rs.getString("detail")));

    var claimed = new java.util.ArrayList<QualityEvaluationService.ClaimedEvaluation>();
    for (Candidate candidate : candidates) {
      boolean selected = remainingToday > 0 && sampling.shouldSample(candidate.diagnosticId(), samplePercent);
      String state = selected ? "PROCESSING" : "SKIPPED";
      int inserted = jdbc.update("""
          insert into rag_quality_evaluations(diagnostic_id, workspace_id, status)
          values (?, ?, ?)
          on conflict (diagnostic_id) do nothing
          """, candidate.diagnosticId(), candidate.workspaceId(), state);
      if (selected && inserted == 1) {
        remainingToday--;
        claimed.add(new QualityEvaluationService.ClaimedEvaluation(candidate.diagnosticId(), candidate.detail()));
      }
    }
    return List.copyOf(claimed);
  }

  public void complete(UUID diagnosticId, QualityEvaluationService.EvaluationResult result) {
    jdbc.update("""
        update rag_quality_evaluations
           set status = 'COMPLETED', evaluated_at = now(), relevance_score = ?, groundedness_score = ?,
               citation_support_score = ?, concern = ?, judge_model = ?, input_tokens = ?, output_tokens = ?
         where diagnostic_id = ? and status = 'PROCESSING'
        """, result.relevance(), result.groundedness(), result.citationSupport(), result.concern(),
        result.model(), result.inputTokens(), result.outputTokens(), diagnosticId);
  }

  public void fail(UUID diagnosticId) {
    jdbc.update("""
        update rag_quality_evaluations set status = 'FAILED', evaluated_at = now()
         where diagnostic_id = ? and status = 'PROCESSING'
        """, diagnosticId);
  }

  private record Candidate(UUID diagnosticId, UUID workspaceId, String detail) {}
}
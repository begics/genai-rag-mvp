package com.begics.rag.store;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Provenance of imported papers, one row per paper and workspace. A request first claims the paper, downloads it
 * without holding a transaction, then completes the claim in the transaction that records the upload. A claim
 * that is not completed within the stale period (for example after a crash) can be taken over.
 */
@Repository
public class ScholarlySourceStore {
  private final JdbcTemplate jdbc;

  public ScholarlySourceStore(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** Claims the paper for this request, or reports the finished import or the other request holding it. */
  public Claim claim(UUID workspaceId, String sourceType, String externalId, String subject, Duration staleAfter) {
    UUID token = UUID.randomUUID();
    int inserted = jdbc.update("""
        insert into scholarly_sources(workspace_id, source_type, external_id, imported_by, claim_token)
        values (?, ?, ?, ?, ?)
        on conflict (workspace_id, source_type, external_id) do nothing
        """, workspaceId, sourceType, externalId, subject, token);
    if (inserted == 1) {
      return new Claim.Claimed(token);
    }
    Optional<Imported> imported = findImported(workspaceId, sourceType, externalId);
    if (imported.isPresent()) {
      return new Claim.Existing(imported.get());
    }
    int takenOver = jdbc.update("""
        update scholarly_sources set claim_token = ?, imported_by = ?, claimed_at = now()
         where workspace_id = ? and source_type = ? and external_id = ?
           and object_key is null and claimed_at < now() - make_interval(secs => ?)
        """, token, subject, workspaceId, sourceType, externalId, staleAfter.toSeconds());
    if (takenOver == 1) {
      return new Claim.Claimed(token);
    }
    // The other request may have finished or given up between the statements above.
    return findImported(workspaceId, sourceType, externalId)
        .<Claim>map(Claim.Existing::new)
        .orElse(new Claim.InProgress());
  }

  /** Records the finished import. Must run in the transaction that records the upload. */
  public boolean complete(UUID workspaceId, String sourceType, String externalId, UUID token, String objectKey,
      Provenance provenance) {
    return jdbc.update("""
        update scholarly_sources
           set object_key = ?, title = ?, authors = ?, published_year = ?, license = ?, canonical_url = ?,
               filename = ?, size_bytes = ?, imported_at = now()
         where workspace_id = ? and source_type = ? and external_id = ? and claim_token = ? and object_key is null
        """, objectKey, provenance.title(), provenance.authors(), provenance.publishedYear(), provenance.license(),
        provenance.canonicalUrl(), provenance.filename(), provenance.sizeBytes(),
        workspaceId, sourceType, externalId, token) == 1;
  }

  /** Gives up an unfinished claim so the paper can be imported again at once. */
  public void release(UUID workspaceId, String sourceType, String externalId, UUID token) {
    jdbc.update("""
        delete from scholarly_sources
         where workspace_id = ? and source_type = ? and external_id = ? and claim_token = ? and object_key is null
        """, workspaceId, sourceType, externalId, token);
  }

  public Optional<Imported> findImported(UUID workspaceId, String sourceType, String externalId) {
    return jdbc.query("""
        select object_key, filename, size_bytes from scholarly_sources
         where workspace_id = ? and source_type = ? and external_id = ? and object_key is not null
        """, (rs, row) -> new Imported(rs.getString("object_key"), rs.getString("filename"),
            rs.getLong("size_bytes")),
        workspaceId, sourceType, externalId).stream().findFirst();
  }

  /** The papers imported into a workspace, keyed by the object they became; claims still in progress are left out. */
  public List<Source> importedSources(UUID workspaceId) {
    return jdbc.query("""
        select object_key, source_type, external_id, title, authors, published_year, license, canonical_url
          from scholarly_sources
         where workspace_id = ? and object_key is not null
         order by imported_at, external_id
        """, (rs, row) -> new Source(rs.getString("object_key"), rs.getString("source_type"),
            rs.getString("external_id"), rs.getString("title"), rs.getString("authors"),
            (Integer) rs.getObject("published_year"), rs.getString("license"), rs.getString("canonical_url")),
        workspaceId);
  }

  public record Source(String objectKey, String sourceType, String externalId, String title, String authors,
                       Integer publishedYear, String license, String canonicalUrl) {}

  public sealed interface Claim {
    record Claimed(UUID token) implements Claim {}

    record Existing(Imported imported) implements Claim {}

    record InProgress() implements Claim {}
  }

  public record Imported(String objectKey, String filename, long sizeBytes) {}

  public record Provenance(String title, String authors, Integer publishedYear, String license,
                           String canonicalUrl, String filename, long sizeBytes) {}
}

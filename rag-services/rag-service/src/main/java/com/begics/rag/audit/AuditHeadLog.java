package com.begics.rag.audit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Writes the newest link of the audit chain to the log every hour it changed. Someone who can rewrite the whole table
 * can also recompute its hashes, but not a head that was already recorded outside the database. Backups record it too.
 */
@Component
class AuditHeadLog {
  private static final Logger LOG = LoggerFactory.getLogger(AuditHeadLog.class);

  private final AuditTrail trail;
  private String last = "";

  AuditHeadLog(AuditTrail trail) {
    this.trail = trail;
  }

  @Scheduled(fixedDelayString = "${rag.audit.head-log-interval:1h}", initialDelayString = "1m")
  synchronized void record() {
    try {
      for (AuditTrail.Event head : trail.recent(1)) {
        if (!head.hash().equals(last)) {
          LOG.info("Audit chain head id={} hash={}", head.id(), head.hash());
          last = head.hash();
        }
      }
    } catch (RuntimeException failure) {
      LOG.warn("Could not read the audit chain head: {}", failure.getClass().getSimpleName());
    }
  }
}

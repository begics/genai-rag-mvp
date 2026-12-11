package com.begics.rag.quality;

import java.util.UUID;

final class QualitySamplingPolicy {
  boolean shouldSample(UUID diagnosticId, int samplePercent) {
    if (samplePercent <= 0) {
      return false;
    }
    if (samplePercent >= 100) {
      return true;
    }
    long mixed = diagnosticId.getMostSignificantBits()
        ^ Long.rotateLeft(diagnosticId.getLeastSignificantBits(), 23);
    return Long.remainderUnsigned(mixed, 10_000) < samplePercent * 100L;
  }
}
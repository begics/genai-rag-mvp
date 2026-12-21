package com.begics.rag.ablation;

public interface AblationSettings {
  boolean hypotheticalQueriesEnabled();

  boolean correctiveEnabled(boolean configuredDefault);

  boolean groundingRetryEnabled(boolean configuredDefault);
}
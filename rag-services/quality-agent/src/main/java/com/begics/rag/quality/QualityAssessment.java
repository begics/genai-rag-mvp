package com.begics.rag.quality;

record QualityAssessment(
    int relevance,
    int groundedness,
    int citationSupport,
    String concern,
    Integer inputTokens,
    Integer outputTokens) {}
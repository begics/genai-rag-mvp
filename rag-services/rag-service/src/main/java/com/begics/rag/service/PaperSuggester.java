package com.begics.rag.service;

import com.begics.rag.contract.ApiModels;
import java.util.List;

/**
 * Finds papers outside the workspace that may cover a question the workspace does not. It receives a rewritten
 * keyword search, never the user's question, and must return quickly; failures yield an empty list.
 */
public interface PaperSuggester {
  List<ApiModels.PaperSuggestion> suggest(String searchQuery);
}

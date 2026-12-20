package com.begics.rag.model;

import java.util.List;

/** Suggests short questions a reader may ask next, after a grounded answer. */
public interface FollowUpWriter {
  /** At most three questions, in the language of the question; may be empty. */
  List<String> suggest(String question, String answer);
}

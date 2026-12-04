package com.begics.rag.generation;

@FunctionalInterface
public interface GroundingVerifier {
  boolean isGrounded(String question, String answer, String context);
}

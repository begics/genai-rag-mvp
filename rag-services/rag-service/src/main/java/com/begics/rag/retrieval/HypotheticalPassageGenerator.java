package com.begics.rag.retrieval;

@FunctionalInterface
public interface HypotheticalPassageGenerator {
  String generate(String instruction, String prompt);
}
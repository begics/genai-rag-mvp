package com.begics.rag.generation;

public interface ChatModel {
  String answer(String question, String context);
}

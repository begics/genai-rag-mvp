package com.begics.rag.model;

import com.begics.rag.generation.ChatModel;

public interface StructuredChatModel extends ChatModel {
  String answerWithSchema(String instructions, String context, String jsonSchema);
}

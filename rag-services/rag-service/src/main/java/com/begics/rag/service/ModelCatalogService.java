package com.begics.rag.service;

import com.begics.rag.contract.ApiModels.ModelCatalogResponse;
import com.begics.rag.generation.ChatModel;
import com.begics.rag.model.AgentPlanner;
import org.springframework.stereotype.Service;

@Service
public class ModelCatalogService {
  private final ChatModel chat;
  private final AgentPlanner planner;

  public ModelCatalogService(ChatModel chat, AgentPlanner planner) {
    this.chat = chat;
    this.planner = planner;
  }

  public ModelCatalogResponse current() {
    return new ModelCatalogResponse(
        chat.availableModels(), chat.modelId(), planner.availableModels(), planner.modelId());
  }
}

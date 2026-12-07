package com.begics.rag.model;

import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnProperty(name = "rag.provider", havingValue = "offline", matchIfMissing = true)
class OfflineAgentPlannerConfiguration {
  @Bean
  @ConditionalOnProperty(
      name = "rag.offline-agent-planner.provider", havingValue = "deterministic", matchIfMissing = true)
  AgentPlanner deterministicAgentPlanner() {
    return new AgentPlanner() {
      @Override
      public String modelId() {
        return "offline-deterministic";
      }

      @Override
      public AgentPlan plan(String question, List<AgentDocument> documents) {
        String query = question.strip();
        if (query.length() > 500) {
          int boundary = query.lastIndexOf(' ', 500);
          query = query.substring(0, boundary > 0 ? boundary : 500);
        }
        return new AgentPlan(List.of(query), null, null, null);
      }
    };
  }

}

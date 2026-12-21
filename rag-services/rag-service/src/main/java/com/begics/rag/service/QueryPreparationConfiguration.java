package com.begics.rag.service;

import com.begics.rag.ablation.AblationSettings;
import com.begics.rag.generation.ChatModel;
import com.begics.rag.retrieval.HypotheticalQueryPreparation;
import com.begics.rag.retrieval.QueryPreparation;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class QueryPreparationConfiguration {
  @Bean
  QueryPreparation queryPreparation(ChatModel chat, AblationSettings ablation) {
    return ablation.hypotheticalQueriesEnabled()
        ? new HypotheticalQueryPreparation(chat::answer)
        : QueryPreparation.IDENTITY;
  }
}
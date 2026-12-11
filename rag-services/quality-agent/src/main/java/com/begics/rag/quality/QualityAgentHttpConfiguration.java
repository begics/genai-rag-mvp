package com.begics.rag.quality;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

@Configuration
class QualityAgentHttpConfiguration {
  @Bean
  RestClient.Builder qualityAgentRestClientBuilder() {
    return RestClient.builder();
  }
}
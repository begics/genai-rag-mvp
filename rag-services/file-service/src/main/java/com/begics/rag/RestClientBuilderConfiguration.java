package com.begics.rag;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

@Configuration
class RestClientBuilderConfiguration {
  @Bean
  RestClient.Builder restClientBuilder() {
    return RestClient.builder();
  }
}

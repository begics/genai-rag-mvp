package com.begics.rag.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.http.client.HttpComponentsClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.autoconfigure.ClientHttpRequestFactoryBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Sizes the connection pool of the gateway's HTTP client. Every relayed request goes to the same route
 * (rag-service), and streamed answers and large uploads hold a connection for their whole duration, so Apache
 * HttpClient's defaults (25 in total, 5 per route) would make requests queue behind each other.
 */
@Configuration(proxyBeanMethods = false)
class GatewayHttpClientConfiguration {
  @Bean
  ClientHttpRequestFactoryBuilderCustomizer<HttpComponentsClientHttpRequestFactoryBuilder> gatewayConnectionPool(
      @Value("${rag.gateway.max-connections:200}") int maxConnections) {
    if (maxConnections < 1) throw new IllegalArgumentException("rag.gateway.max-connections must be at least 1");
    return builder -> builder.withConnectionManagerCustomizer(connections -> connections
        .setMaxConnTotal(maxConnections)
        .setMaxConnPerRoute(maxConnections));
  }
}

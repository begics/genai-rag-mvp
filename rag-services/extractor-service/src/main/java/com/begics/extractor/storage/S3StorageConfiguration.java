package com.begics.extractor.storage;

import java.net.URI;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;

@Configuration(proxyBeanMethods = false)
class S3StorageConfiguration {
  @Bean(destroyMethod = "close")
  S3Client s3Client(
      @Value("${app.s3.endpoint}") String endpoint,
      @Value("${app.s3.region}") String region,
      @Value("${app.s3.access-key}") String accessKey,
      @Value("${app.s3.secret-key}") String secretKey,
      @Value("${app.s3.connect-timeout:5s}") Duration connectTimeout,
      @Value("${app.s3.socket-timeout:60s}") Duration socketTimeout,
      @Value("${app.s3.api-call-timeout:5m}") Duration apiCallTimeout) {
    return S3Client.builder()
        .endpointOverride(URI.create(endpoint))
        .region(Region.of(region))
        .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey)))
        .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
        .httpClientBuilder(
            UrlConnectionHttpClient.builder().connectionTimeout(connectTimeout).socketTimeout(socketTimeout))
        .overrideConfiguration(ClientOverrideConfiguration.builder().apiCallTimeout(apiCallTimeout).build())
        .build();
  }
}

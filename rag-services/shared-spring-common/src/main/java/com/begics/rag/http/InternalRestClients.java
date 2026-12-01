package com.begics.rag.http;

import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

public final class InternalRestClients {
  private InternalRestClients() {}

  public static RestClient.Builder cloneBuilder(
      RestClient.Builder prototype, Duration connectTimeout, Duration readTimeout) {
    return prototype.clone().requestFactory(requestFactory(connectTimeout, readTimeout));
  }

  public static JdkClientHttpRequestFactory requestFactory(Duration connectTimeout, Duration readTimeout) {
    HttpClient httpClient = HttpClient.newBuilder()
        .connectTimeout(connectTimeout)
        .build();
    JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
    factory.setReadTimeout(readTimeout);
    return factory;
  }
}

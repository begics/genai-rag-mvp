package com.begics.rag.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.begics.rag.preparation.DocumentUploadService;
import com.begics.rag.service.WorkspaceAccessService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(
    classes = UploadMultipartRequestIntegrationTest.TestApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "spring.main.banner-mode=off",
        "spring.flyway.enabled=false",
        "spring.servlet.multipart.max-file-size=16KB",
        "spring.servlet.multipart.max-request-size=8KB"
    })
class UploadMultipartRequestIntegrationTest {
  private static final int MAX_REQUEST_BYTES = 8 * 1024;
  private static final String BOUNDARY = "rag-upload-limit-test-boundary";
  private static final String USERNAME = "upload-test";
  private static final String PASSWORD = "upload-test-password";

  @LocalServerPort int port;
  @MockitoBean DocumentUploadService uploadService;
  @MockitoBean WorkspaceAccessService workspaces;

  private final HttpClient httpClient = HttpClient.newHttpClient();

  @Test
  void acceptsRealMultipartRequestJustBelowServletRequestLimit() throws Exception {
    UUID workspaceId = UUID.randomUUID();
    when(workspaces.resolve(any(Authentication.class), isNull())).thenReturn(workspaceId);
    when(uploadService.uploadBatch(anyList(), isNull(), eq(workspaceId), eq(USERNAME), isNull()))
        .thenReturn(List.of());

    byte[] body = multipartBody(MAX_REQUEST_BYTES - 1);
    assertThat(body).hasSize(MAX_REQUEST_BYTES - 1);

    HttpResponse<String> response = send(body);

    assertThat(response.statusCode()).isEqualTo(201);
    verify(uploadService).uploadBatch(anyList(), isNull(), eq(workspaceId), eq(USERNAME), isNull());
  }

  @Test
  void rejectsRealMultipartRequestJustAboveServletRequestLimitAsSafe413() throws Exception {
    byte[] body = multipartBody(MAX_REQUEST_BYTES + 1);
    assertThat(body).hasSize(MAX_REQUEST_BYTES + 1);

    HttpResponse<String> response = send(body);

    assertThat(response.statusCode()).isEqualTo(413);
    assertThat(response.body()).contains("UPLOAD_TOO_LARGE", "The upload exceeds the allowed size.");
    assertThat(response.headers().firstValue("X-Error-ID")).isPresent();
    assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
    verifyNoInteractions(uploadService, workspaces);
  }

  private HttpResponse<String> send(byte[] body) throws Exception {
    String credentials = Base64.getEncoder().encodeToString(
        (USERNAME + ":" + PASSWORD).getBytes(StandardCharsets.US_ASCII));
    HttpRequest request = HttpRequest.newBuilder(
            URI.create("http://127.0.0.1:" + port + "/api/uploads/batch"))
        .header("Authorization", "Basic " + credentials)
        .header("Content-Type", "multipart/form-data; boundary=" + BOUNDARY)
        .POST(HttpRequest.BodyPublishers.ofByteArray(body))
        .build();
    return httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
  }

  private byte[] multipartBody(int requestBytes) {
    byte[] prefix = ("--" + BOUNDARY + "\r\n"
        + "Content-Disposition: form-data; name=\"files\"; filename=\"payload.txt\"\r\n"
        + "Content-Type: text/plain\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
    byte[] suffix = ("\r\n--" + BOUNDARY + "--\r\n").getBytes(StandardCharsets.US_ASCII);
    int fileBytes = requestBytes - prefix.length - suffix.length;
    if (fileBytes < 0) throw new IllegalArgumentException("Multipart request size is too small");
    byte[] body = new byte[requestBytes];
    System.arraycopy(prefix, 0, body, 0, prefix.length);
    Arrays.fill(body, prefix.length, prefix.length + fileBytes, (byte) 'a');
    System.arraycopy(suffix, 0, body, prefix.length + fileBytes, suffix.length);
    return body;
  }

  @SpringBootConfiguration
  @EnableAutoConfiguration(excludeName = {
      "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration",
      "org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration",
      "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration",
      "org.springframework.boot.autoconfigure.security.oauth2.resource.servlet.OAuth2ResourceServerAutoConfiguration"
  })
  @Import({UploadController.class, ApiExceptionHandler.class, TestSecurityConfiguration.class})
  static class TestApplication {}

  @Configuration(proxyBeanMethods = false)
  static class TestSecurityConfiguration {
    @Bean
    UserDetailsService testUsers() {
      return new InMemoryUserDetailsManager(User.withUsername(USERNAME)
          .password("{noop}" + PASSWORD).roles("UPLOAD_TEST").build());
    }

    @Bean
    SecurityFilterChain testSecurity(HttpSecurity http) throws Exception {
      return http.csrf(csrf -> csrf.disable())
          .authorizeHttpRequests(authorize -> authorize.anyRequest().authenticated())
          .httpBasic(Customizer.withDefaults())
          .build();
    }
  }
}

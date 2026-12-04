package com.begics.rag.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;

class InfomaniakStreamingUsageIntegrationTest {
  @Test
  void springAiRequestsAndDeliversFinalUsageFromAnOpenAiCompatibleStream() throws Exception {
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    AtomicReference<String> requestBody = new AtomicReference<>();
    server.createContext("/v1/chat/completions", exchange -> {
      requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      byte[] body = """
          data: {"id":"test","object":"chat.completion.chunk","created":123,"model":"model","choices":[{"index":0,"delta":{"role":"assistant","content":"Hello"},"finish_reason":null}]}

          data: {"id":"test","object":"chat.completion.chunk","created":123,"model":"model","choices":[],"usage":{"prompt_tokens":11,"completion_tokens":7,"total_tokens":18}}

          data: [DONE]

          """.getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
      exchange.sendResponseHeaders(200, body.length);
      try (var output = exchange.getResponseBody()) {
        output.write(body);
      }
    });
    server.start();
    try {
      var model = OpenAiChatModel.builder().options(OpenAiChatOptions.builder()
          .baseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1")
          .apiKey("test").model("model").maxRetries(0).build()).build();
      List<Usage> observed = new ArrayList<>();

      String answer = InfomaniakAiModels.streamAnswer(model,
          InfomaniakAiModels.groundedAnswerPrompt("question", "context"),
          new ProviderTextRedactor(), ignored -> {}, observed::add);

      assertThat(answer).isEqualTo("Hello");
      assertThat(requestBody.get()).contains("\"include_usage\":true");
      assertThat(observed).hasSize(1);
      assertThat(observed.getFirst().getPromptTokens()).isEqualTo(11);
      assertThat(observed.getFirst().getCompletionTokens()).isEqualTo(7);
    } finally {
      server.stop(0);
    }
  }
}

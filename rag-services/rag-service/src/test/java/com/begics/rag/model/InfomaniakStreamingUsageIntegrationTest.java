package com.begics.rag.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.testsupport.StubServer;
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
    StubServer server = new StubServer();
    AtomicReference<String> requestBody = new AtomicReference<>();
    server.on("/v1/chat/completions", exchange -> {
      requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      StubServer.respond(exchange, 200, "text/event-stream", """
          data: {"id":"test","object":"chat.completion.chunk","created":123,"model":"model","choices":[{"index":0,"delta":{"role":"assistant","content":"Hello"},"finish_reason":null}]}

          data: {"id":"test","object":"chat.completion.chunk","created":123,"model":"model","choices":[],"usage":{"prompt_tokens":11,"completion_tokens":7,"total_tokens":18}}

          data: [DONE]

          """);
    });
    try {
      var model = OpenAiChatModel.builder().options(OpenAiChatOptions.builder()
          .baseUrl(server.uri("/v1").toString())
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
      server.close();
    }
  }
}

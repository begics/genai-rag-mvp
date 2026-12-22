package com.begics.rag.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class DifficultyRouterTest {
  private final HeuristicDifficultyClassifier heuristic = new HeuristicDifficultyClassifier();
  private final ObjectMapper objectMapper = new ObjectMapper();

  @Test
  void heuristicClassifiesSimpleModerateAndComplexQuestionsAcrossLanguages() {
    assertThat(heuristic.classify("What is revDSG?").difficulty())
        .isEqualTo(DifficultyClassifier.Difficulty.SIMPLE);
    assertThat(heuristic.classify("Wann wurde das Gesetz erlassen?").difficulty())
        .isEqualTo(DifficultyClassifier.Difficulty.SIMPLE);
    assertThat(heuristic.classify("Qu'est-ce que le RGPD?").difficulty())
        .isEqualTo(DifficultyClassifier.Difficulty.SIMPLE);

    assertThat(heuristic.classify("Compare GDPR and revDSG breach notification deadlines.").difficulty())
        .isEqualTo(DifficultyClassifier.Difficulty.COMPLEX);
    assertThat(heuristic.classify("Fasse die wichtigsten Pflichten zusammen.").difficulty())
        .isEqualTo(DifficultyClassifier.Difficulty.COMPLEX);
    assertThat(heuristic.classify("Who is the controller? Where are logs stored?").difficulty())
        .isEqualTo(DifficultyClassifier.Difficulty.COMPLEX);
    assertThat(heuristic.classify("Explain the retention rule and also the deletion workflow.").difficulty())
        .isEqualTo(DifficultyClassifier.Difficulty.COMPLEX);

    assertThat(heuristic.classify("How long must audit records be kept in the archive?").difficulty())
        .isEqualTo(DifficultyClassifier.Difficulty.MODERATE);
    assertThat(heuristic.classify("   ").confidence()).isZero();
  }

  @Test
  void explicitPresetAlwaysWinsAndDisabledRouterDefaultsToBalanced() {
    SimpleMeterRegistry meters = new SimpleMeterRegistry();
    DifficultyRouter enabled = new DifficultyRouter(true,
        q -> new DifficultyClassifier.DifficultyDecision(
            DifficultyClassifier.Difficulty.COMPLEX, 0.99, "stub", "always complex"),
        null, 0.55, meters);

    DifficultyRouter.RoutingResult explicit = enabled.resolve("Compare A and B", "fast");
    assertThat(explicit.preset()).isEqualTo(AnswerPreset.FAST);
    assertThat(explicit.source()).isEqualTo("explicit");

    DifficultyRouter.RoutingResult routed = enabled.resolve("Compare A and B", "auto");
    assertThat(routed.preset()).isEqualTo(AnswerPreset.DEEP);
    assertThat(routed.source()).isEqualTo("routed");

    DifficultyRouter disabled = DifficultyRouter.disabled();
    DifficultyRouter.RoutingResult off = disabled.resolve("Compare A and B", null);
    assertThat(off.preset()).isEqualTo(AnswerPreset.BALANCED);
    assertThat(off.source()).isEqualTo("disabled");

    assertThat(meters.get("rag.router.decisions").tag("source", "explicit").tag("preset", "fast").counter().count())
        .isEqualTo(1.0);
    assertThat(meters.get("rag.router.decisions").tag("source", "routed").tag("preset", "deep").counter().count())
        .isEqualTo(1.0);
  }

  @Test
  void lowConfidenceAndClassifierFailuresFallBackSafely() {
    SimpleMeterRegistry meters = new SimpleMeterRegistry();
    DifficultyRouter lowConfidence = new DifficultyRouter(true,
        q -> new DifficultyClassifier.DifficultyDecision(
            DifficultyClassifier.Difficulty.COMPLEX, 0.30, "lora", "uncertain"),
        heuristic, 0.55, meters);

    DifficultyRouter.RoutingResult fallbackLow = lowConfidence.resolve("Compare A and B");
    assertThat(fallbackLow.preset()).isEqualTo(AnswerPreset.BALANCED);
    assertThat(fallbackLow.source()).isEqualTo("fallback");

    DifficultyRouter erroring = new DifficultyRouter(true,
        q -> {
          throw new IllegalStateException("classifier down");
        },
        heuristic, 0.55, meters);

    DifficultyRouter.RoutingResult fallbackHeuristic = erroring.resolve("What is RAG?");
    assertThat(fallbackHeuristic.preset()).isEqualTo(AnswerPreset.FAST);
    assertThat(fallbackHeuristic.source()).isEqualTo("routed");
    assertThat(meters.get("rag.router.fallbacks").tag("reason", "low_confidence").counter().count()).isEqualTo(1.0);
    assertThat(meters.get("rag.router.fallbacks").tag("reason", "classifier_error").counter().count()).isEqualTo(1.0);
  }

  @Test
  void httpClassifierPostsToLoopbackAndValidatesStructuredResponse() throws IOException {
    AtomicReference<String> receivedBody = new AtomicReference<>();
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/classify", exchange -> {
      receivedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      byte[] body = "{\"difficulty\":\"COMPLEX\",\"confidence\":0.91,\"reason\":\"multi-hop\"}"
          .getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("Content-Type", "application/json");
      exchange.sendResponseHeaders(200, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    server.start();
    try {
      URI endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/classify");
      HttpDifficultyClassifier client = new HttpDifficultyClassifier(endpoint, Duration.ofSeconds(2), objectMapper);
      DifficultyClassifier.DifficultyDecision decision = client.classify("Compare X and Y");
      assertThat(decision.difficulty()).isEqualTo(DifficultyClassifier.Difficulty.COMPLEX);
      assertThat(decision.confidence()).isEqualTo(0.91);
      assertThat(decision.classifier()).isEqualTo(HttpDifficultyClassifier.NAME);
      assertThat(decision.reason()).isEqualTo("multi-hop");
      assertThat(receivedBody.get()).contains("Compare X and Y");

      assertThatThrownBy(() -> client.parseResponse("{\"difficulty\":\"EXTREME\",\"confidence\":0.8}"))
          .isInstanceOf(IllegalStateException.class);
      assertThatThrownBy(() -> client.parseResponse("{\"difficulty\":\"SIMPLE\",\"confidence\":1.5}"))
          .isInstanceOf(IllegalStateException.class);
      assertThatThrownBy(() -> client.parseResponse("{\"difficulty\":\"SIMPLE\"}"))
          .isInstanceOf(IllegalStateException.class);
    } finally {
      server.stop(0);
    }
  }

  @Test
  void httpClassifierRejectsNonLoopbackAndUnsafeUris() {
    assertThatThrownBy(() -> new HttpDifficultyClassifier(
        URI.create("https://example.com/classify"), Duration.ofSeconds(1), objectMapper))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new HttpDifficultyClassifier(
        URI.create("http://user:pass@127.0.0.1:8080/classify"), Duration.ofSeconds(1), objectMapper))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new HttpDifficultyClassifier(
        URI.create("ftp://127.0.0.1:8080/classify"), Duration.ofSeconds(1), objectMapper))
        .isInstanceOf(IllegalArgumentException.class);
  }
}

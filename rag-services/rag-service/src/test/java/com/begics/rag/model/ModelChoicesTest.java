package com.begics.rag.model;

import static org.assertj.core.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ModelChoicesTest {
  private static StructuredChatModel chat(String id) {
    return new StructuredChatModel() {
      public String modelId() { return id; }
      public String answer(String question, String context) { return id; }
      public String answerWithSchema(String instructions, String context, String schema) { return id; }
    };
  }

  @Test
  void switchesPerRequestWithoutChangingTheDefaultAndStreamsTheSelectedModel() {
    var chat = new SelectableChatModel("default", " alternative,alternative ", ModelChoicesTest::chat);
    assertThat(chat.availableModels()).containsExactly("default", "alternative");
    assertThat(chat.modelId()).isEqualTo("default");
    var pieces = new ArrayList<String>();
    assertThat(chat.select("alternative").answer("q", "c", pieces::add)).isEqualTo("alternative");
    assertThat(chat.select("alternative").modelId()).isEqualTo("alternative");
    assertThat(pieces).containsExactly("alternative");
    assertThat(chat.answer("q", "c")).isEqualTo("default");
    assertThat(chat.answerWithSchema("i", "c", "{}")).isEqualTo("default");
    assertThat(chat.select("").answer("q", "c")).isEqualTo("default");
  }

  @Test
  void rejectsUnlistedModelsAndEndpointsWithoutCallingAProvider() {
    var models = new ModelChoices<>("default", "", ModelChoicesTest::chat);
    assertThatThrownBy(() -> models.select("embedding-model")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ModelChoices<>("https://remote.test", "", ModelChoicesTest::chat))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> new ModelChoices<>("default", "invalid model", ModelChoicesTest::chat))
        .isInstanceOf(IllegalStateException.class);
    String many = java.util.stream.IntStream.range(0, 17).mapToObj(i -> "model-" + i)
        .collect(java.util.stream.Collectors.joining(","));
    assertThatThrownBy(() -> new ModelChoices<>("default", many, ModelChoicesTest::chat))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void keepsPlannerChoicesSeparateAndDoesNotMutateOtherRequests() {
    var planner = new SelectableAgentPlanner("planner-default", "planner-alternative",
        id -> (q, docs) -> new AgentPlanner.AgentPlan(List.of(id), null, null, null));
    assertThat(planner.availableModels()).containsExactly("planner-default", "planner-alternative");
    assertThat(planner.modelId()).isEqualTo("planner-default");
    assertThat(planner.select("planner-alternative").plan("q", List.of()).searchQueries())
        .containsExactly("planner-alternative");
    assertThat(planner.select("planner-alternative").modelId()).isEqualTo("planner-alternative");
    assertThat(planner.plan("q", List.of()).searchQueries()).containsExactly("planner-default");
    assertThatThrownBy(() -> planner.select("chat-only")).isInstanceOf(IllegalArgumentException.class);
  }
}

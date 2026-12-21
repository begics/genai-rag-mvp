package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.MigratedDatabase;
import com.begics.rag.improvement.AnswerFeedbackService;
import com.begics.rag.testsupport.PostgresDatabase;
import com.begics.rag.testsupport.SharedPostgres;
import com.begics.rag.testsupport.StoreTestData;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class FeedbackGoldenDraftIT {
  static final PostgresDatabase POSTGRES = SharedPostgres.newDatabase();

  @Test
  @SuppressWarnings("unchecked")
  void exportsOnlyTheWorkspacesNotHelpfulAnswersAsReviewCases() throws Exception {
    JdbcTemplate jdbc = new JdbcTemplate(MigratedDatabase.reset(POSTGRES, 3));
    UUID mine = StoreTestData.workspace(jdbc, "mine");
    UUID other = StoreTestData.workspace(jdbc, "other");
    String insert = "insert into answer_feedback(workspace_id, subject, question, answer, helpful, comment) "
        + "values (?, 'u', ?, 'a', ?, ?)";
    jdbc.update(insert, mine, "Good question", true, null);
    jdbc.update(insert, mine, "Bad one", false, "Wrong date");
    jdbc.update(insert, mine, "Bad two", false, null);
    jdbc.update(insert, other, "Someone else's", false, "secret");

    Map<String, Object> draft = new AnswerFeedbackService(jdbc).goldenDraft(mine, 50);

    List<Map<String, Object>> cases = (List<Map<String, Object>>) draft.get("cases");
    assertThat(cases).extracting(c -> c.get("question")).containsExactly("Bad two", "Bad one");
    assertThat(cases.get(1).get("rationale")).isEqualTo("Marked not helpful: Wrong date");
    assertThat(cases.get(0).get("rationale")).isEqualTo("Marked not helpful.");
    assertThat(cases).allSatisfy(c -> {
      assertThat(c.get("needsReview")).isEqualTo(true);
      assertThat((List<?>) c.get("required")).isEmpty();
    });
    assertThat(draft.get("version")).isEqualTo(1);
    assertThat(new AnswerFeedbackService(jdbc).goldenDraft(mine, 1).get("cases")).asList().hasSize(1);
  }
}

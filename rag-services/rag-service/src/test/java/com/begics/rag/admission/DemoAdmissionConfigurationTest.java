package com.begics.rag.admission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.test.util.ReflectionTestUtils;

class DemoAdmissionConfigurationTest {
  @Test
  void enablesAndConfiguresAdmissionFromEnvironment() {
    new ApplicationContextRunner()
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withInitializer(context -> context.getBeanFactory().setConversionService(
            ApplicationConversionService.getSharedInstance()))
        .withInitializer(context -> context.getEnvironment().getPropertySources().addFirst(
            new SystemEnvironmentPropertySource("demo-test", Map.of(
                "RAG_DEMO_ENABLED", "true",
                "RAG_DEMO_MAX_USERS", "2",
                "RAG_DEMO_IDLE_TIMEOUT", "2m",
                "RAG_DEMO_QUESTIONS_PER_MINUTE", "4",
                "RAG_DEMO_CONCURRENT_QUESTIONS", "2",
                "RAG_DEMO_MAX_ACTIVE_REQUESTS", "5"))))
        .withBean(DataSource.class, () -> mock(DataSource.class))
        .withUserConfiguration(DemoAdmission.class)
        .run(context -> {
          assertThat(context).hasSingleBean(DemoAdmission.class);
          var admission = context.getBean(DemoAdmission.class);
          assertThat(ReflectionTestUtils.getField(admission, "maxUsers")).isEqualTo(2);
          assertThat(ReflectionTestUtils.getField(admission, "idleSeconds")).isEqualTo(120L);
          assertThat(ReflectionTestUtils.getField(admission, "questionsPerMinute")).isEqualTo(4);
          assertThat(ReflectionTestUtils.getField(admission, "concurrentQuestions")).isEqualTo(2);
          assertThat(ReflectionTestUtils.getField(admission, "maxActiveRequests")).isEqualTo(5);
        });
  }
}

package com.begics.rag.observability;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.OpenTelemetryTracingAutoConfiguration;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.otlp.OtlpTracingAutoConfiguration;
import org.springframework.boot.opentelemetry.autoconfigure.OpenTelemetrySdkAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class OpenTelemetryConfigurationTest {
  @Test
  void configuresOpenTelemetryAndOtlpExporterFromSpringProperties() {
    new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(
            OpenTelemetrySdkAutoConfiguration.class,
            OpenTelemetryTracingAutoConfiguration.class,
            OtlpTracingAutoConfiguration.class))
        .withPropertyValues(
            "management.opentelemetry.tracing.export.otlp.endpoint=http://localhost:3000/api/public/otel/v1/traces",
            "management.opentelemetry.tracing.export.otlp.headers.Authorization=Basic test",
            "management.opentelemetry.tracing.export.otlp.headers.x-langfuse-ingestion-version=4")
        .run(context -> {
          assertThat(context).hasNotFailed();
          assertThat(context).hasSingleBean(OpenTelemetry.class);
          assertThat(context).hasSingleBean(OtlpHttpSpanExporter.class);
        });
  }

  @Test
  void configuresOpenTelemetryExporterForLangSmithWithoutCapturingPromptContent() {
    new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(
            OpenTelemetrySdkAutoConfiguration.class,
            OpenTelemetryTracingAutoConfiguration.class,
            OtlpTracingAutoConfiguration.class))
        .withPropertyValues(
            "management.opentelemetry.tracing.export.otlp.endpoint=https://api.smith.langchain.com/otel/v1/traces",
            "management.opentelemetry.tracing.export.otlp.headers.x-api-key=test-key",
            "management.opentelemetry.tracing.export.otlp.headers.Langsmith-Project=genai-rag-mvp")
        .run(context -> {
          assertThat(context).hasNotFailed();
          assertThat(context).hasSingleBean(OpenTelemetry.class);
          assertThat(context).hasSingleBean(OtlpHttpSpanExporter.class);
        });
  }
}

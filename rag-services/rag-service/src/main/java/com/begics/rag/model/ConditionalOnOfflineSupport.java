package com.begics.rag.model;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.autoconfigure.condition.AnyNestedCondition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Conditional;

@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Conditional(ConditionalOnOfflineSupport.OfflineOrLocal.class)
@interface ConditionalOnOfflineSupport {
  final class OfflineOrLocal extends AnyNestedCondition {
    OfflineOrLocal() {
      super(ConfigurationPhase.REGISTER_BEAN);
    }

    @ConditionalOnProperty(name = "rag.provider", havingValue = "offline", matchIfMissing = true)
    static class Offline {}

    @ConditionalOnProperty(name = "rag.provider", havingValue = "local")
    static class Local {}
  }
}
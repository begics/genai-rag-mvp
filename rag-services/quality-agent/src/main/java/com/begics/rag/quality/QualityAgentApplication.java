package com.begics.rag.quality;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(QualityAgentProperties.class)
public class QualityAgentApplication {
  public static void main(String[] args) {
    SpringApplication.run(QualityAgentApplication.class, args);
  }
}
package com.begics.rag.security;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;

@SpringBootApplication(exclude = DataSourceAutoConfiguration.class)
public class SecurityServiceApplication {
  public static void main(String[] args) {
    SpringApplication.run(SecurityServiceApplication.class, args);
  }
}

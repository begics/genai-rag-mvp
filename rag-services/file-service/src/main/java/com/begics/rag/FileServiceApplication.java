package com.begics.fileservice;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = "com.begics.rag")
public class FileServiceApplication {
  public static void main(String[] args) {
    SpringApplication.run(FileServiceApplication.class, args);
  }
}

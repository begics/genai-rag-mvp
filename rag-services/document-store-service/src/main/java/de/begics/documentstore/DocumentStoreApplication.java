package de.begics.documentstore;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.ComponentScan;

@SpringBootApplication
@ComponentScan(basePackages = {
    "de.begics.documentstore",
    "com.begics.rag.service",
    "com.begics.rag.contract"
})
public class DocumentStoreApplication {

    public static void main(String[] args) {
        SpringApplication.run(DocumentStoreApplication.class, args);
    }

}

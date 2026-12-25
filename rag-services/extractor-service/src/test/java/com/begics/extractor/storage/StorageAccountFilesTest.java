package com.begics.extractor.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** The keys that s3-init writes for this service win over keys from the environment. */
class StorageAccountFilesTest {
  @TempDir
  Path folder;

  @Test
  void readsItsOwnStorageAccountFromTheMountedFolder() throws Exception {
    Files.writeString(folder.resolve("app.s3.access-key"), "extractor-service");
    Files.writeString(folder.resolve("app.s3.secret-key"), "generated");
    assertKeys(folder, "extractor-service", "generated");
  }

  @Test
  void keepsTheConfiguredKeysWithoutTheFolder() {
    assertKeys(folder.resolve("missing"), "configured", "configured-secret");
  }

  private static void assertKeys(Path accountFolder, String accessKey, String secretKey) {
    new ApplicationContextRunner()
        .withSystemProperties("storage.account.dir=" + accountFolder, "S3_ACCESS_KEY=configured",
            "S3_SECRET_KEY=configured-secret")
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .run(context -> {
          assertEquals(accessKey, context.getEnvironment().getProperty("app.s3.access-key"));
          assertEquals(secretKey, context.getEnvironment().getProperty("app.s3.secret-key"));
        });
  }
}

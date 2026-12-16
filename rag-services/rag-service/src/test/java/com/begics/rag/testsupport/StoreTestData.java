package com.begics.rag.testsupport;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** Small builders for store integration tests. */
public final class StoreTestData {
  private StoreTestData() {}

  /** Inserts a workspace row and returns its id. */
  public static UUID workspace(JdbcTemplate jdbc, String name) {
    UUID id = UUID.randomUUID();
    jdbc.update("insert into workspaces(id, name) values (?, ?)", id, name);
    return id;
  }

  /** A vector of the given size whose first two components are set; the rest are zero. */
  public static float[] vector(int dimensions, float first, float second) {
    float[] values = new float[dimensions];
    values[0] = first;
    values[1] = second;
    return values;
  }
}

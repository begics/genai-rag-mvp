package com.begics.rag.store;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class JdbcDocumentStoreSessionTest {

  /**
   * The default {@code hnsw.ef_search} of 40 found 0.705 of the exact neighbours for off-topic questions in the
   * multi-workspace benchmark, 200 found all of them; the setting must be in force for the search statement.
   */
  @Test
  void widensTheVectorCandidateListBeforeSearching() throws Exception {
    DataSource dataSource = mock(DataSource.class);
    Connection connection = mock(Connection.class);
    Statement settings = mock(Statement.class);
    PreparedStatement search = mock(PreparedStatement.class);
    ResultSet rows = mock(ResultSet.class);
    when(dataSource.getConnection()).thenReturn(connection);
    when(connection.getAutoCommit()).thenReturn(true);
    when(connection.createStatement()).thenReturn(settings);
    when(connection.prepareStatement(anyString())).thenReturn(search);
    when(search.executeQuery()).thenReturn(rows);

    new JdbcDocumentStore(new JdbcTemplate(dataSource))
        .search(UUID.randomUUID(), "question", new float[] {1f, 0f}, "model", 5);

    var order = inOrder(settings, search);
    order.verify(settings).execute("set local hnsw.iterative_scan = relaxed_order");
    order.verify(settings).execute("set local hnsw.ef_search = 200");
    order.verify(search).executeQuery();
  }
}

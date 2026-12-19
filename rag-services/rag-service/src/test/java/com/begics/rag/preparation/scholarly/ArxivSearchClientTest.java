package com.begics.rag.preparation.scholarly;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class ArxivSearchClientTest {
  private static final String FEED = """
      <?xml version="1.0" encoding="UTF-8"?>
      <feed xmlns="http://www.w3.org/2005/Atom">
        <entry>
          <id>http://arxiv.org/abs/1706.03762v7</id>
          <title>Attention Is
            All You Need</title>
          <author><name>Ashish Vaswani</name></author>
          <author><name>Noam Shazeer</name></author>
        </entry>
        <entry><id>http://example.org/not-arxiv</id><title>Skipped</title></entry>
        <entry><id>http://arxiv.org/abs/2401.01234v1</id><title></title></entry>
        <entry><id>http://arxiv.org/abs/hep-th/9901001v2</id><title>Old style</title></entry>
      </feed>
      """;

  private final SafeHttpFetcher fetcher = mock(SafeHttpFetcher.class);
  private final AtomicReference<URI> requested = new AtomicReference<>();

  private void serves(int status, String body) {
    doAnswer(call -> {
      requested.set(call.getArgument(0));
      ((OutputStream) call.getArgument(3)).write(body.getBytes(StandardCharsets.UTF_8));
      return new SafeHttpFetcher.Fetched(status, "application/atom+xml", call.getArgument(0));
    }).when(fetcher).get(any(URI.class), anyString(), anyLong(), any(OutputStream.class));
  }

  private ArxivSearchClient client(Duration interval) {
    return new ArxivSearchClient(fetcher, URI.create("https://export.arxiv.org/api/query"), Duration.ofSeconds(5),
        interval);
  }

  @Test
  void buildsARequiredTermSearchFromAtMostSixSignificantWords() {
    assertThat(ArxivSearchClient.query("Transformer attention: self-attention, in NLP & the BERT model; GPT 2017"))
        .isEqualTo("all:transformer AND all:attention AND all:self-attention AND all:nlp AND all:the AND all:bert");
    assertThat(ArxivSearchClient.query("a b -- ;")).isEmpty();
    assertThat(ArxivSearchClient.query(null)).isEmpty();
  }

  @Test
  void returnsArxivPapersWithTitleAuthorsAndYearAndSkipsUnusableEntries() {
    serves(200, FEED);
    var papers = client(Duration.ZERO).suggest("attention transformer");
    assertThat(papers).hasSize(2);
    assertThat(papers.getFirst().arxivId()).isEqualTo("1706.03762");
    assertThat(papers.getFirst().title()).isEqualTo("Attention Is All You Need");
    assertThat(papers.getFirst().authors()).containsExactly("Ashish Vaswani", "Noam Shazeer");
    assertThat(papers.getFirst().year()).isEqualTo(2017);
    assertThat(papers.get(1).arxivId()).isEqualTo("hep-th/9901001");
    assertThat(requested.get().toString())
        .startsWith("https://export.arxiv.org/api/query?search_query=all%3Aattention+AND+all%3Atransformer")
        .endsWith("&start=0&max_results=5");
  }

  @Test
  void anErrorStatusAMalformedFeedOrAnEmptySearchYieldsNoSuggestions() {
    serves(503, "busy");
    assertThat(client(Duration.ZERO).suggest("attention")).isEmpty();
    serves(200, "<feed><entry>");
    assertThat(client(Duration.ZERO).suggest("attention")).isEmpty();
    assertThat(client(Duration.ZERO).suggest("a b")).isEmpty();
  }

  @Test
  void aSlowAnswerIsAbandonedWithinTheBudget() {
    doAnswer(call -> {
      Thread.sleep(5_000);
      return null;
    }).when(fetcher).get(any(URI.class), anyString(), anyLong(), any(OutputStream.class));
    var quick = new ArxivSearchClient(fetcher, URI.create("https://export.arxiv.org/api/query"),
        Duration.ofMillis(200), Duration.ZERO);
    long started = System.nanoTime();
    assertThat(quick.suggest("attention")).isEmpty();
    assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
  }

  @Test
  void aRequestThatWouldHaveToWaitForArxivSpacingIsSkipped() {
    serves(200, FEED);
    var spaced = client(Duration.ofMinutes(1));
    assertThat(spaced.suggest("attention")).isNotEmpty();
    assertThat(spaced.suggest("attention")).isEmpty();
    verify(fetcher, org.mockito.Mockito.times(1)).get(any(URI.class), anyString(), anyLong(), any(OutputStream.class));
  }

  @Test
  void nothingIsRequestedForASearchWithoutSignificantWords() {
    client(Duration.ZERO).suggest("an of");
    verify(fetcher, never()).get(any(URI.class), anyString(), anyLong(), any(OutputStream.class));
  }
}

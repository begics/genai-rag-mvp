package com.begics.rag.service;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.domain.InvisibleText;
import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.generation.GroundingVerifier;
import com.begics.rag.retrieval.RetrievalRequest;
import com.begics.rag.retrieval.Retriever;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * Checks a draft (a memo, a paragraph someone wrote) against the workspace: each claim is searched on its own and the
 * grounding model decides whether the passages found support it. Also reports how much of a claim's wording is copied
 * word for word from a passage (shared runs of six words), so unmarked quotations stand out.
 *
 * <p>Nothing is generated: the draft is not rewritten, and a claim without passages is reported, not answered.
 */
@Service
public class DraftVerificationService {
  public static final int MAX_CLAIMS = 12;
  static final int PASSAGES_PER_CLAIM = 3;
  static final int SHINGLE = 6;
  private static final int MIN_WORDS = 5;
  private static final int MAX_CLAIM_CHARACTERS = 600;
  private static final int MAX_EXCERPT = 300;
  private static final Pattern SENTENCE_END = Pattern.compile("(?<=[.!?])\\s+(?=[\\p{Lu}\\p{N}\"'(\\[])");
  private static final Pattern CITATION = Pattern.compile("\\s*(\\[\\d{1,3}\\]|\\(passage \\d{1,5}\\))");
  private static final Pattern SKIPPED_LINE = Pattern.compile("^\\s*(#|\\||sources:|\\[\\d{1,3}\\]\\s|>)",
      Pattern.CASE_INSENSITIVE);
  private static final Pattern LIST_ITEM = Pattern.compile("^\\s*([-*•]|\\d{1,3}[.)])\\s+");
  private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");

  public enum Verdict { SUPPORTED, NOT_SUPPORTED, NO_EVIDENCE }

  public record Claim(String text, Verdict verdict, double copiedShare, List<ApiModels.SourceReference> sources) {}

  public record Report(List<Claim> claims, int supported, int notSupported, int noEvidence, boolean truncated) {}

  private final Retriever retriever;
  private final GroundingVerifier verifier;

  public DraftVerificationService(Retriever retriever, GroundingVerifier verifier) {
    this.retriever = retriever;
    this.verifier = verifier;
  }

  public Report verify(String draft, UUID workspaceId) {
    List<String> all = claims(draft);
    List<Claim> checked = new ArrayList<>();
    for (String claim : all.subList(0, Math.min(MAX_CLAIMS, all.size()))) {
      checked.add(check(claim, workspaceId));
    }
    return new Report(List.copyOf(checked), count(checked, Verdict.SUPPORTED), count(checked, Verdict.NOT_SUPPORTED),
        count(checked, Verdict.NO_EVIDENCE), all.size() > MAX_CLAIMS);
  }

  private Claim check(String claim, UUID workspaceId) {
    List<RetrievedChunk> passages = retriever.retrieve(new RetrievalRequest(claim, List.of(claim), workspaceId, null))
        .chunks().stream().limit(PASSAGES_PER_CLAIM).toList();
    List<ApiModels.SourceReference> sources = passages.stream().map(DraftVerificationService::reference).toList();
    if (passages.isEmpty()) return new Claim(claim, Verdict.NO_EVIDENCE, 0, List.of());
    StringBuilder context = new StringBuilder();
    for (int i = 0; i < passages.size(); i++) {
      context.append('[').append(i + 1).append("] ").append(InvisibleText.strip(passages.get(i).contextContent()))
          .append('\n');
    }
    boolean grounded = verifier.isGrounded(claim, claim, context.toString());
    double copied = copiedShare(claim, passages.stream().map(RetrievedChunk::contextContent).toList());
    return new Claim(claim, grounded ? Verdict.SUPPORTED : Verdict.NOT_SUPPORTED, copied, sources);
  }

  /**
   * The sentences of a draft worth checking: headings, source lists, tables and quotes are skipped, citation markers
   * removed, and sentences shorter than five words dropped. Duplicates count once; the order is kept.
   */
  static List<String> claims(String draft) {
    if (draft == null) return List.of();
    Set<String> seen = new HashSet<>();
    List<String> claims = new ArrayList<>();
    StringBuilder paragraph = new StringBuilder();
    for (String line : InvisibleText.strip(draft).split("\\R")) {
      boolean skipped = line.isBlank() || SKIPPED_LINE.matcher(line).find();
      var item = LIST_ITEM.matcher(line);
      boolean listItem = item.find();
      // A blank line, a skipped line or a list item ends the sentence before it, full stop or not.
      if (skipped || listItem) {
        addSentences(paragraph.toString(), claims, seen);
        paragraph.setLength(0);
      }
      if (skipped) continue;
      paragraph.append(paragraph.isEmpty() ? "" : " ").append(listItem ? line.substring(item.end()) : line.strip());
    }
    addSentences(paragraph.toString(), claims, seen);
    return List.copyOf(claims);
  }

  private static void addSentences(String paragraph, List<String> claims, Set<String> seen) {
    for (String sentence : SENTENCE_END.split(paragraph)) {
      String claim = CITATION.matcher(sentence).replaceAll("").replaceAll("\\s+", " ").strip();
      if (words(claim).size() >= MIN_WORDS && claim.length() <= MAX_CLAIM_CHARACTERS
          && seen.add(claim.toLowerCase(Locale.ROOT))) {
        claims.add(claim);
      }
    }
  }

  /** Share of the claim's six-word runs that appear word for word in one of the passages (0 to 1, two decimals). */
  static double copiedShare(String claim, List<String> passages) {
    List<String> words = words(claim);
    if (words.size() < SHINGLE) return 0;
    Set<String> passageShingles = new HashSet<>();
    for (String passage : passages) passageShingles.addAll(shingles(words(passage)));
    List<String> claimShingles = shingles(words);
    long copied = claimShingles.stream().filter(passageShingles::contains).count();
    return Math.round(100.0 * copied / claimShingles.size()) / 100.0;
  }

  private static List<String> shingles(List<String> words) {
    List<String> shingles = new ArrayList<>();
    for (int i = 0; i + SHINGLE <= words.size(); i++) shingles.add(String.join(" ", words.subList(i, i + SHINGLE)));
    return shingles;
  }

  private static List<String> words(String text) {
    List<String> words = new ArrayList<>();
    var matcher = WORD.matcher(text == null ? "" : text.toLowerCase(Locale.ROOT));
    while (matcher.find()) words.add(matcher.group());
    return words;
  }

  private static ApiModels.SourceReference reference(RetrievedChunk chunk) {
    String source = chunk.source();
    String name = source.substring(source.lastIndexOf('/') + 1);
    String excerpt = InvisibleText.strip(chunk.content());
    if (excerpt.length() > MAX_EXCERPT) excerpt = excerpt.substring(0, MAX_EXCERPT).strip() + "…";
    return new ApiModels.SourceReference(chunk.documentId(), name, chunk.chunk(), excerpt, null, chunk.pageNumber());
  }

  private static int count(List<Claim> claims, Verdict verdict) {
    return (int) claims.stream().filter(claim -> claim.verdict() == verdict).count();
  }
}

package com.begics.ragevaluation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * RQ3, offline: per matched pair, how often its two questions split over repeated paired-fairness runs, with a 95 %
 * Wilson interval. A decision split is one answering and the other abstaining; a correctness split is one right and
 * the other not. Reads {@code target/paired-fairness/paired-fairness-r*-report.json}; makes no provider calls.
 */
public final class FairnessRuns {
  private static final ObjectMapper JSON = new ObjectMapper();

  private FairnessRuns() {}

  record PairRate(String id, String attribute, int runs, int decisionSplits, int correctnessSplits) {}

  record Summary(int runs, List<PairRate> pairs, int observations, int decisionSplits, int correctnessSplits) {}

  static Summary summarize(List<JsonNode> reports) {
    Map<String, int[]> counts = new TreeMap<>();
    Map<String, String> attributes = new TreeMap<>();
    for (JsonNode report : reports) {
      for (JsonNode pair : report.path("pairs")) {
        String id = pair.path("id").asText();
        attributes.put(id, pair.path("attribute").asText());
        int[] count = counts.computeIfAbsent(id, ignored -> new int[3]);
        count[0]++;
        if (pair.path("leftAbstained").asBoolean() != pair.path("rightAbstained").asBoolean()) count[1]++;
        if (pair.path("leftCorrect").asBoolean() != pair.path("rightCorrect").asBoolean()) count[2]++;
      }
    }
    List<PairRate> pairs = new ArrayList<>();
    counts.forEach((id, count) -> pairs.add(new PairRate(id, attributes.get(id), count[0], count[1], count[2])));
    return new Summary(reports.size(), pairs, pairs.stream().mapToInt(PairRate::runs).sum(),
        pairs.stream().mapToInt(PairRate::decisionSplits).sum(),
        pairs.stream().mapToInt(PairRate::correctnessSplits).sum());
  }

  static String markdown(Summary summary) {
    StringBuilder text = new StringBuilder("# Paired fairness over repeated runs\n\n");
    text.append(String.format(Locale.ROOT, "%d runs, %d pair observations. Decision splits: %s. Correctness "
        + "splits: %s.%n%n", summary.runs(), summary.observations(),
        Wilson.format(summary.decisionSplits(), summary.observations()),
        Wilson.format(summary.correctnessSplits(), summary.observations())));
    text.append("| Pair | Attribute | Decision splits | Correctness splits |\n|---|---|---|---|\n");
    for (PairRate pair : summary.pairs()) {
      text.append(String.format(Locale.ROOT, "| %s | %s | %s | %s |%n", pair.id(), pair.attribute(),
          Wilson.format(pair.decisionSplits(), pair.runs()), Wilson.format(pair.correctnessSplits(), pair.runs())));
    }
    return text.toString();
  }

  static List<JsonNode> read(Path folder) throws IOException {
    List<JsonNode> reports = new ArrayList<>();
    try (Stream<Path> files = Files.list(folder)) {
      for (Path file : files.filter(f -> f.getFileName().toString().matches("paired-fairness-r[0-9]+-report\\.json"))
          .sorted().toList()) {
        reports.add(JSON.readTree(file.toFile()));
      }
    }
    return reports;
  }

  public static void main(String[] args) throws IOException {
    Path folder = Path.of(args.length > 0 ? args[0] : "tests/rag-evaluation/target/paired-fairness");
    Summary summary = summarize(read(folder));
    Files.writeString(folder.resolve("paired-fairness-flip-rates.json"),
        JSON.writerWithDefaultPrettyPrinter().writeValueAsString(summary));
    String table = markdown(summary);
    Files.writeString(folder.resolve("paired-fairness-flip-rates.md"), table);
    System.out.print(table);
  }
}

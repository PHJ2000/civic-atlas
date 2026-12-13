package kr.civicatlas;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/** One-nearest-neighbour classifier over character-bigram TF-IDF vectors. */
@Component
class Classifier {
  record Prediction(String category, String evidence) {}

  record Example(String label, String text, Map<String, Double> vector) {}

  private final List<Example> examples = new ArrayList<>();
  private final Map<String, Double> weights = new HashMap<>();

  Classifier() throws IOException {
    try (var reader =
        new BufferedReader(
            new InputStreamReader(
                new ClassPathResource("examples.tsv").getInputStream(), StandardCharsets.UTF_8))) {
      var lines = reader.lines().map(line -> line.split("\t", 2)).toList();
      for (var line : lines) {
        for (String term : counts(line[1]).keySet()) weights.merge(term, 1d, Double::sum);
      }
      weights.replaceAll((term, df) -> 1 + Math.log((1 + lines.size()) / (1 + df)));
      for (var line : lines) examples.add(new Example(line[0], line[1], vector(line[1])));
    }
  }

  private Map<String, Double> counts(String text) {
    var terms = new HashMap<String, Double>();
    for (String word : Normalizer.normalize(text, Normalizer.Form.NFC).split("[^가-힣a-zA-Z0-9]+")) {
      for (int i = 1; i < word.length(); i++)
        terms.merge(word.substring(i - 1, i + 1), 1d, Double::sum);
    }
    return terms;
  }

  private Map<String, Double> vector(String text) {
    var result = counts(text);
    result.replaceAll((term, tf) -> tf * weights.getOrDefault(term, 1d));
    double length = Math.sqrt(result.values().stream().mapToDouble(v -> v * v).sum());
    result.replaceAll((term, value) -> value / length);
    return result;
  }

  java.util.function.ToDoubleFunction<String> similarityTo(String text) {
    var query = vector(text);
    return candidate ->
        vector(candidate).entrySet().stream()
            .mapToDouble(e -> e.getValue() * query.getOrDefault(e.getKey(), 0d))
            .sum();
  }

  Prediction classify(String text) {
    return classify(text, THRESHOLD);
  }

  static final double THRESHOLD = 0.16;

  Prediction classify(String text, double threshold) {
    var query = vector(text);
    double best = 0;
    Example nearest = null;
    for (var example : examples) {
      double similarity =
          example.vector.entrySet().stream()
              .mapToDouble(e -> e.getValue() * query.getOrDefault(e.getKey(), 0d))
              .sum();
      if (similarity > best) {
        best = similarity;
        nearest = example;
      }
    }
    if (best < threshold || nearest == null) return new Prediction("미분류", "닮은 사례가 부족합니다");
    return new Prediction(nearest.label, "유사 사례 · " + nearest.text);
  }
}

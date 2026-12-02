package kr.civicatlas;

import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EvaluationTest {
    record Result(int correct, int recommended, int correctRecommendations, List<String> errors) {}

    Result measure(Classifier model, String split, double threshold) throws Exception {
        int correct = 0, recommended = 0, correctRecommendations = 0;
        List<String> errors = new ArrayList<>();
        for (String line : Files.readAllLines(Path.of("src/test/resources/eval", split + ".tsv"))) {
            String[] example = line.split("\t");
            String prediction = model.classify(example[1], threshold).category();
            boolean match = prediction.equals(example[0]);
            if (match) correct++;
            else errors.add(example[1] + " | " + example[0] + " → " + prediction);
            if (!prediction.equals("미분류")) {
                recommended++;
                if (match) correctRecommendations++;
            }
        }
        return new Result(correct, recommended, correctRecommendations, errors);
    }

    @Test void reproduceThresholdAndHoldout() throws Exception {
        var model = new Classifier();
        int best = -1;
        double chosen = 0;
        for (double threshold : new double[]{0.1, 0.16, 0.22, 0.28, 0.34, 0.40}) {
            Result result = measure(model, "dev", threshold);
            System.out.println("DEV " + threshold + " correct=" + result.correct);
            if (result.correct >= best) {
                chosen = threshold;
                best = result.correct;
            }
        }
        System.out.println("CHOSEN " + chosen);
        assertEquals(chosen, Classifier.THRESHOLD);
        System.out.println("HOLDOUT " + measure(model, "holdout", chosen));
    }
}

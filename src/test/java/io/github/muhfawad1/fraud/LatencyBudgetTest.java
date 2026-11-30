package io.github.muhfawad1.fraud;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The scoring path (features plus ONNX inference) has a budget of 10 ms at p99, a fraction of an
 * authorisation's end-to-end budget. The test asserts half of that, on whatever machine runs it.
 */
class LatencyBudgetTest {

  @Test
  void p99ScoringLatencyIsWithinBudget() throws Exception {
    List<Fixtures.Row> rows = Fixtures.parity();
    try (FraudModel model = FraudModel.fromClasspath("/model/fraud-v1.onnx")) {
      Map<String, CardHistory> histories = new HashMap<>();
      for (int warm = 0; warm < 2_000; warm++) model.score(rows.get(warm % rows.size()).features());
      long[] nanos = new long[20_000];
      for (int i = 0; i < nanos.length; i++) {
        Transaction t = rows.get(i % rows.size()).transaction();
        CardHistory h = histories.getOrDefault(t.cardId(), CardHistory.EMPTY);
        long start = System.nanoTime();
        float score = model.score(FeatureExtractor.features(t, h));
        nanos[i] = System.nanoTime() - start;
        assertThat(score).isBetween(0f, 1f);
        histories.put(t.cardId(), h.with(t.timestamp(), t.amount(), FeatureExtractor.DAY));
      }
      Arrays.sort(nanos);
      double p50 = nanos[nanos.length / 2] / 1e6;
      double p99 = nanos[(int) (nanos.length * 0.99)] / 1e6;
      System.out.printf(
          "scoring latency: p50 %.3f ms, p99 %.3f ms over %d transactions%n",
          p50, p99, nanos.length);
      assertThat(p99).isLessThan(5.0);
    }
  }
}

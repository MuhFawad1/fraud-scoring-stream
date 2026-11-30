package io.github.muhfawad1.fraud;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Training/serving parity: replaying the training script's events through the Java feature code and
 * the ONNX model must reproduce the features and scores that training computed.
 */
class ParityTest {

  static FraudModel model;
  static List<Fixtures.Row> rows;

  @BeforeAll
  static void load() throws Exception {
    model = FraudModel.fromClasspath("/model/fraud-v1.onnx");
    rows = Fixtures.parity();
  }

  @AfterAll
  static void close() throws Exception {
    model.close();
  }

  @Test
  void fixtureCoversFraudAndNormalTraffic() {
    assertThat(rows).hasSizeGreaterThan(1000);
    assertThat(rows.stream().filter(r -> r.label() == 1).count()).isGreaterThan(20);
  }

  @Test
  void featuresMatchTrainingExactly() {
    Map<String, CardHistory> histories = new HashMap<>();
    for (Fixtures.Row row : rows) {
      Transaction t = row.transaction();
      CardHistory h = histories.getOrDefault(t.cardId(), CardHistory.EMPTY);
      float[] features = FeatureExtractor.features(t, h);
      for (int i = 0; i < features.length; i++) {
        assertThat(features[i])
            .as("%s feature %s", t.transactionId(), FeatureExtractor.FEATURES.get(i))
            .isCloseTo(
                row.features()[i], within(Math.max(1e-6f, Math.abs(row.features()[i]) * 1e-6f)));
      }
      histories.put(t.cardId(), h.with(t.timestamp(), t.amount(), FeatureExtractor.DAY));
    }
  }

  @Test
  void onnxScoresMatchScikitLearn() throws Exception {
    double worst = 0;
    for (Fixtures.Row row : rows)
      worst = Math.max(worst, Math.abs(model.score(row.features()) - row.score()));
    assertThat(worst).isLessThan(1e-5);
  }
}

package io.github.muhfawad1.fraud;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.TestInputTopic;
import org.apache.kafka.streams.TestOutputTopic;
import org.apache.kafka.streams.TopologyTestDriver;
import org.apache.kafka.streams.test.TestRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FraudTopologyTest {

  @TempDir java.nio.file.Path stateDir;
  FraudModel model;
  SimpleMeterRegistry registry;
  TopologyTestDriver driver;
  TestInputTopic<String, String> input;
  TestOutputTopic<String, Score> scores;
  TestOutputTopic<String, String> deadLetter;

  @BeforeEach
  void start() {
    model = FraudModel.fromClasspath("/model/fraud-v1.onnx");
    registry = new SimpleMeterRegistry();
    Properties props = new Properties();
    props.put(StreamsConfig.APPLICATION_ID_CONFIG, "fraud-test");
    props.put(StreamsConfig.STATE_DIR_CONFIG, stateDir.toString());
    var topics =
        new FraudTopology.Topics("transactions", "transaction-scores", "transactions-dead-letter");
    driver = new TopologyTestDriver(FraudTopology.build(model, registry, topics), props);
    input =
        driver.createInputTopic(
            "transactions", Serdes.String().serializer(), Serdes.String().serializer());
    scores =
        driver.createOutputTopic(
            "transaction-scores",
            Serdes.String().deserializer(),
            Json.serde(Score.class).deserializer());
    deadLetter =
        driver.createOutputTopic(
            "transactions-dead-letter",
            Serdes.String().deserializer(),
            Serdes.String().deserializer());
  }

  @AfterEach
  void stop() throws Exception {
    driver.close();
    model.close();
  }

  @Test
  void scoresEveryTransactionAsTrainingDid() throws Exception {
    List<Fixtures.Row> rows = Fixtures.parity();
    for (Fixtures.Row row : rows) {
      input.pipeInput(
          new TestRecord<>(null, row.json(), Instant.ofEpochMilli(row.transaction().timestamp())));
    }
    List<org.apache.kafka.streams.KeyValue<String, Score>> out = scores.readKeyValuesToList();
    assertThat(out).hasSameSizeAs(rows);
    for (int i = 0; i < rows.size(); i++) {
      Score s = out.get(i).value;
      Fixtures.Row row = rows.get(i);
      assertThat(out.get(i).key).isEqualTo(row.transaction().cardId()); // keyed by card
      assertThat(s.transactionId()).isEqualTo(row.transaction().transactionId());
      assertThat(s.score())
          .isCloseTo(row.score(), within(1e-5)); // history came from the state store
      assertThat(s.decision()).isEqualTo(model.decide((float) s.score()));
      assertThat(s.modelVersion()).isEqualTo("fraud-v1");
      assertThat(s.fallback()).isFalse();
    }
    double counted =
        registry.find("fraud.decisions").counters().stream().mapToDouble(c -> c.count()).sum();
    assertThat(counted).isEqualTo(rows.size());
    assertThat(registry.find("fraud.scoring.latency").timer().count()).isEqualTo(rows.size());
  }

  @Test
  void aBurstOnOneCardEscalatesBecauseOfItsHistory() {
    // Domestic, daytime, an ordinary merchant: nothing alarming about one payment alone.
    long t = 1_767_225_600_000L + 14 * FeatureExtractor.HOUR;
    input.pipeInput(
        event("t0", "card_burst", t - FeatureExtractor.DAY / 2, 42.0, "clothing", "US"));
    for (int i = 1; i <= 6; i++) {
      input.pipeInput(event("t" + i, "card_burst", t + i * 120_000L, 250.0, "clothing", "US"));
    }
    // The sixth payment again, on a card with the same normal history but no burst.
    input.pipeInput(
        event("q0", "card_quiet", t - FeatureExtractor.DAY / 2, 42.0, "clothing", "US"));
    input.pipeInput(event("q1", "card_quiet", t + 6 * 120_000L, 250.0, "clothing", "US"));

    List<Score> out = scores.readValuesToList();
    List<Decision> burst = out.subList(1, 7).stream().map(Score::decision).toList();
    assertThat(burst.getFirst()).isEqualTo(Decision.APPROVE);
    assertThat(burst.getLast()).isEqualTo(Decision.DECLINE);
    assertThat(out.getLast().decision()).isEqualTo(Decision.APPROVE);
    assertThat(out.get(6).score()).isGreaterThan(out.getLast().score() + 0.5);
  }

  @Test
  void malformedEventsGoToTheDeadLetterTopicWithTheReason() {
    input.pipeInput("not json at all");
    input.pipeInput("{\"transaction_id\": \"t1\", \"card_id\": \"c1\"}");
    assertThat(scores.isEmpty()).isTrue();
    List<String> dead = deadLetter.readValuesToList();
    assertThat(dead).hasSize(2);
    assertThat(dead.get(1)).contains("is required").contains("\"raw\"");
  }

  private static String event(
      String id, String card, long ts, double amount, String mcc, String country) {
    return Json.write(
        java.util.Map.of(
            "transaction_id", id,
            "card_id", card,
            "timestamp", ts,
            "amount", amount,
            "merchant_category", mcc,
            "country", country,
            "card_country", "US"));
  }
}

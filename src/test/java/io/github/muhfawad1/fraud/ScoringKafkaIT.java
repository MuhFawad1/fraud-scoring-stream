package io.github.muhfawad1.fraud;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.apache.kafka.streams.KafkaStreams;
import org.apache.kafka.streams.StreamsConfig;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

/** The full application against a real broker: exactly-once, repartitioned, stateful. */
@Testcontainers
class ScoringKafkaIT {

  @Container static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0");

  @Test
  void scoresAStreamOfTransactionsExactlyOnce() throws Exception {
    String bootstrap = KAFKA.getBootstrapServers();
    try (Admin admin = Admin.create(Map.of("bootstrap.servers", bootstrap))) {
      admin
          .createTopics(
              List.of(
                  new NewTopic("transactions", 3, (short) 1),
                  new NewTopic("transaction-scores", 3, (short) 1),
                  new NewTopic("transactions-dead-letter", 1, (short) 1)))
          .all()
          .get();
    }
    List<Fixtures.Row> rows = Fixtures.parity().subList(0, 300);

    Properties props = new Properties();
    props.put(StreamsConfig.APPLICATION_ID_CONFIG, "fraud-it-" + UUID.randomUUID());
    props.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
    props.put(StreamsConfig.PROCESSING_GUARANTEE_CONFIG, StreamsConfig.EXACTLY_ONCE_V2);
    props.put(StreamsConfig.STATE_DIR_CONFIG, Files.createTempDirectory("fraud-it").toString());
    props.put(StreamsConfig.COMMIT_INTERVAL_MS_CONFIG, 100);
    var topics =
        new FraudTopology.Topics("transactions", "transaction-scores", "transactions-dead-letter");
    try (FraudModel model = FraudModel.fromClasspath("/model/fraud-v1.onnx");
        KafkaStreams streams =
            new KafkaStreams(
                FraudTopology.build(model, new SimpleMeterRegistry(), topics), props)) {
      streams.start();
      try (KafkaProducer<String, String> producer =
          new KafkaProducer<>(
              Map.of(
                  ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap,
                  ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                  ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class))) {
        for (Fixtures.Row row : rows)
          producer.send(
              new ProducerRecord<>("transactions", row.transaction().cardId(), row.json()));
        producer.send(new ProducerRecord<>("transactions", "bad", "{oops"));
      }

      List<Score> scores = new ArrayList<>();
      try (KafkaConsumer<String, String> consumer =
          new KafkaConsumer<>(
              Map.of(
                  ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG,
                  bootstrap,
                  ConsumerConfig.GROUP_ID_CONFIG,
                  "it-reader",
                  ConsumerConfig.AUTO_OFFSET_RESET_CONFIG,
                  "earliest",
                  ConsumerConfig.ISOLATION_LEVEL_CONFIG,
                  "read_committed",
                  ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG,
                  StringDeserializer.class,
                  ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG,
                  StringDeserializer.class))) {
        consumer.subscribe(List.of("transaction-scores", "transactions-dead-letter"));
        long deadline = System.currentTimeMillis() + 120_000;
        int dead = 0;
        while ((scores.size() < rows.size() || dead < 1) && System.currentTimeMillis() < deadline) {
          for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(500))) {
            if (r.topic().equals("transaction-scores"))
              scores.add(Json.MAPPER.readValue(r.value(), Score.class));
            else dead++;
          }
        }
        assertThat(dead).isEqualTo(1);
      }
      assertThat(scores).hasSize(rows.size());
      assertThat(scores.stream().map(Score::transactionId).distinct().count())
          .isEqualTo(rows.size()); // no duplicates
      assertThat(scores).allMatch(s -> !s.fallback() && s.modelVersion().equals("fraud-v1"));
    }
  }
}

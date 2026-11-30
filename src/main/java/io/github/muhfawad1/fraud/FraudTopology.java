package io.github.muhfawad1.fraud;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.Topology;
import org.apache.kafka.streams.kstream.Branched;
import org.apache.kafka.streams.kstream.Consumed;
import org.apache.kafka.streams.kstream.KStream;
import org.apache.kafka.streams.kstream.Named;
import org.apache.kafka.streams.kstream.Produced;
import org.apache.kafka.streams.kstream.Repartitioned;
import org.apache.kafka.streams.state.Stores;

/**
 * transactions -> parse -> (invalid: dead-letter topic) -> key by card -> score -> scores.
 *
 * <p>Re-keying by card puts all of a card's transactions on one partition and one state store, so
 * its history is complete and its events are scored in order.
 */
public final class FraudTopology {

  public record Topics(String input, String output, String deadLetter) {}

  private FraudTopology() {}

  public static Topology build(FraudModel model, MeterRegistry registry, Topics topics) {
    Serde<Transaction> transactionSerde = Json.serde(Transaction.class);
    StreamsBuilder builder = new StreamsBuilder();
    builder.addStateStore(
        Stores.keyValueStoreBuilder(
            Stores.persistentKeyValueStore(ScoringProcessor.STORE),
            Serdes.String(),
            CardHistorySerde.serde()));

    Map<String, KStream<String, Parsed>> parsed =
        builder.stream(topics.input(), Consumed.with(Serdes.String(), Serdes.String()))
            .mapValues(Parsed::of, Named.as("parse"))
            .split(Named.as("parse-"))
            .branch((key, p) -> p.transaction() != null, Branched.as("ok"))
            .defaultBranch(Branched.as("invalid"));

    parsed
        .get("parse-invalid")
        .mapValues(
            p -> Json.write(Map.of("error", p.error(), "raw", p.raw())), Named.as("dead-letter"))
        .to(topics.deadLetter(), Produced.with(Serdes.String(), Serdes.String()));

    parsed
        .get("parse-ok")
        .mapValues(Parsed::transaction, Named.as("transaction"))
        .selectKey((key, t) -> t.cardId(), Named.as("key-by-card"))
        .repartition(
            Repartitioned.<String, Transaction>as("by-card")
                .withKeySerde(Serdes.String())
                .withValueSerde(transactionSerde))
        .processValues(
            () -> new ScoringProcessor(model, registry), Named.as("score"), ScoringProcessor.STORE)
        .to(topics.output(), Produced.with(Serdes.String(), Json.serde(Score.class)));
    return builder.build();
  }

  /** A raw event: a valid transaction, or the reason it is not one. */
  record Parsed(Transaction transaction, String error, String raw) {
    static Parsed of(String raw) {
      try {
        return new Parsed(Transaction.fromJson(Json.parse(raw)), null, raw);
      } catch (Exception e) {
        return new Parsed(
            null, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), raw);
      }
    }
  }
}

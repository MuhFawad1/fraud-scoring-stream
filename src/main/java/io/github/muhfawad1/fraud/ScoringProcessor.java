package io.github.muhfawad1.fraud;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import org.apache.kafka.streams.processor.api.FixedKeyProcessor;
import org.apache.kafka.streams.processor.api.FixedKeyProcessorContext;
import org.apache.kafka.streams.processor.api.FixedKeyRecord;
import org.apache.kafka.streams.state.KeyValueStore;

/**
 * Features, score and decision for each transaction, with the card's history in a fault-tolerant
 * state store. If the model fails, the payment goes to review: a fraud check must not decline good
 * customers or approve everything because it is broken.
 */
public final class ScoringProcessor implements FixedKeyProcessor<String, Transaction, Score> {

  public static final String STORE = "card-history";

  private final FraudModel model;
  private final Timer latency;
  private final Counter fallbacks;
  private final Map<Decision, Counter> decisions = new EnumMap<>(Decision.class);
  private FixedKeyProcessorContext<String, Score> context;
  private KeyValueStore<String, CardHistory> store;

  public ScoringProcessor(FraudModel model, MeterRegistry registry) {
    this.model = model;
    this.latency =
        Timer.builder("fraud.scoring.latency")
            .description("Feature computation plus model inference, per transaction")
            .publishPercentiles(0.5, 0.99)
            .serviceLevelObjectives(
                Duration.ofMillis(1), Duration.ofMillis(5), Duration.ofMillis(10))
            .register(registry);
    this.fallbacks =
        Counter.builder("fraud.model.fallbacks")
            .description("Decisions made without the model")
            .register(registry);
    for (Decision d : Decision.values()) {
      decisions.put(
          d,
          Counter.builder("fraud.decisions")
              .tag("decision", d.name().toLowerCase())
              .register(registry));
    }
  }

  @Override
  public void init(FixedKeyProcessorContext<String, Score> context) {
    this.context = context;
    this.store = context.getStateStore(STORE);
  }

  @Override
  public void process(FixedKeyRecord<String, Transaction> record) {
    Transaction t = record.value();
    CardHistory history = Objects.requireNonNullElse(store.get(t.cardId()), CardHistory.EMPTY);
    long started = System.nanoTime();
    float[] features = FeatureExtractor.features(t, history);
    double score;
    Decision decision;
    boolean fallback = false;
    try {
      float s = model.score(features);
      score = s;
      decision = model.decide(s);
    } catch (Exception e) {
      score = -1;
      decision = Decision.REVIEW;
      fallback = true;
      fallbacks.increment();
    }
    long elapsed = System.nanoTime() - started;
    latency.record(elapsed, java.util.concurrent.TimeUnit.NANOSECONDS);
    decisions.get(decision).increment();
    store.put(t.cardId(), history.with(t.timestamp(), t.amount(), FeatureExtractor.DAY));
    context.forward(
        record.withValue(
            new Score(
                t.transactionId(),
                t.cardId(),
                score,
                decision,
                model.version(),
                fallback,
                elapsed / 1_000,
                System.currentTimeMillis())));
  }
}

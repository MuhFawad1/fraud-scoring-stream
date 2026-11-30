package io.github.muhfawad1.fraud;

import io.micrometer.core.instrument.binder.jvm.JvmGcMetrics;
import io.micrometer.core.instrument.binder.jvm.JvmMemoryMetrics;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import org.apache.kafka.streams.KafkaStreams;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.errors.StreamsUncaughtExceptionHandler;

/** Configuration from the environment; exactly-once processing; metrics and health on :9090. */
public final class App {

  private App() {}

  public static void main(String[] args) throws Exception {
    Map<String, String> env = System.getenv();
    String modelPath = env.get("MODEL_PATH");
    FraudModel model =
        modelPath == null
            ? FraudModel.fromClasspath("/model/fraud-v1.onnx")
            : FraudModel.fromPath(Path.of(modelPath));
    PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
    new JvmMemoryMetrics().bindTo(registry);
    new JvmGcMetrics().bindTo(registry);

    FraudTopology.Topics topics =
        new FraudTopology.Topics(
            env.getOrDefault("INPUT_TOPIC", "transactions"),
            env.getOrDefault("OUTPUT_TOPIC", "transaction-scores"),
            env.getOrDefault("DEAD_LETTER_TOPIC", "transactions-dead-letter"));
    Properties props = new Properties();
    props.put(
        StreamsConfig.APPLICATION_ID_CONFIG, env.getOrDefault("APPLICATION_ID", "fraud-scoring"));
    props.put(
        StreamsConfig.BOOTSTRAP_SERVERS_CONFIG,
        env.getOrDefault("BOOTSTRAP_SERVERS", "localhost:9092"));
    props.put(StreamsConfig.PROCESSING_GUARANTEE_CONFIG, StreamsConfig.EXACTLY_ONCE_V2);
    props.put(StreamsConfig.STATE_DIR_CONFIG, env.getOrDefault("STATE_DIR", "/tmp/fraud-scoring"));
    props.put(StreamsConfig.NUM_STREAM_THREADS_CONFIG, env.getOrDefault("STREAM_THREADS", "2"));

    KafkaStreams streams = new KafkaStreams(FraudTopology.build(model, registry, topics), props);
    streams.setUncaughtExceptionHandler(
        e -> StreamsUncaughtExceptionHandler.StreamThreadExceptionResponse.REPLACE_THREAD);
    HealthServer health =
        new HealthServer(
            Integer.parseInt(env.getOrDefault("METRICS_PORT", "9090")),
            registry,
            () -> streams.state() == KafkaStreams.State.RUNNING);

    CountDownLatch stopped = new CountDownLatch(1);
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(() -> {
              streams.close(Duration.ofSeconds(30));
              health.close();
              try {
                model.close();
              } catch (Exception ignored) {
                // shutting down
              }
              stopped.countDown();
            }));
    health.start();
    streams.start();
    stopped.await();
  }
}

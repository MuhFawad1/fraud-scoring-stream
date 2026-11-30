package io.github.muhfawad1.fraud;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * The ONNX model and the decision policy it ships with.
 *
 * <p>Version, feature names and thresholds travel in the model's own metadata, so a model can only
 * be served by a build that computes exactly the features it was trained on.
 */
public final class FraudModel implements AutoCloseable {

  private static final String INPUT = "features";
  private static final String OUTPUT = "probabilities";

  private final OrtEnvironment env;
  private final OrtSession session;
  private final String version;
  private final float reviewThreshold;
  private final float declineThreshold;

  private FraudModel(OrtEnvironment env, OrtSession session, Map<String, String> meta) {
    this.env = env;
    this.session = session;
    this.version = require(meta, "version");
    List<String> expected = Arrays.asList(require(meta, "features").split(","));
    if (!expected.equals(FeatureExtractor.FEATURES)) {
      throw new IllegalStateException(
          "model "
              + version
              + " expects "
              + expected
              + ", this build computes "
              + FeatureExtractor.FEATURES);
    }
    this.reviewThreshold = Float.parseFloat(require(meta, "review_threshold"));
    this.declineThreshold = Float.parseFloat(require(meta, "decline_threshold"));
    if (!(0 < reviewThreshold && reviewThreshold <= declineThreshold && declineThreshold <= 1)) {
      throw new IllegalStateException("thresholds must satisfy 0 < review <= decline <= 1");
    }
  }

  public static FraudModel load(byte[] onnx) {
    OrtEnvironment env = OrtEnvironment.getEnvironment();
    try {
      OrtSession session = env.createSession(onnx, new OrtSession.SessionOptions());
      return new FraudModel(env, session, session.getMetadata().getCustomMetadata());
    } catch (OrtException e) {
      throw new IllegalStateException("cannot load the model", e);
    }
  }

  public static FraudModel fromPath(Path path) {
    try {
      return load(Files.readAllBytes(path));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public static FraudModel fromClasspath(String resource) {
    try (InputStream in = FraudModel.class.getResourceAsStream(resource)) {
      if (in == null) throw new IllegalStateException("no model at " + resource);
      return load(in.readAllBytes());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Fraud probability for one transaction's features. */
  public float score(float[] features) throws OrtException {
    try (OnnxTensor input = OnnxTensor.createTensor(env, new float[][] {features});
        OrtSession.Result result = session.run(Map.of(INPUT, input))) {
      float[][] probabilities = (float[][]) result.get(OUTPUT).orElseThrow().getValue();
      return probabilities[0][1];
    }
  }

  public Decision decide(float score) {
    if (score >= declineThreshold) return Decision.DECLINE;
    if (score >= reviewThreshold) return Decision.REVIEW;
    return Decision.APPROVE;
  }

  public String version() {
    return version;
  }

  public float reviewThreshold() {
    return reviewThreshold;
  }

  public float declineThreshold() {
    return declineThreshold;
  }

  @Override
  public void close() throws OrtException {
    session.close();
  }

  private static String require(Map<String, String> meta, String key) {
    String value = meta.get(key);
    if (value == null || value.isBlank())
      throw new IllegalStateException("model metadata lacks " + key);
    return value;
  }
}

package io.github.muhfawad1.fraud;

import java.util.List;
import java.util.Set;

/**
 * Turns a transaction and its card's history into the model's input.
 *
 * <p>This is the serving half of a contract whose training half is {@code model/train.py} ({@code
 * FeatureState}). The definitions, their order and even the summation order match, and {@code
 * FeatureParityTest} replays the training script's events to prove it.
 */
public final class FeatureExtractor {

  public static final List<String> FEATURES =
      List.of(
          "amount_log",
          "txn_count_1h",
          "amount_sum_1h",
          "txn_count_24h",
          "amount_ratio_24h",
          "foreign",
          "night",
          "risky_mcc",
          "seconds_since_last");

  static final long HOUR = 3_600_000L;
  static final long DAY = 86_400_000L;
  private static final Set<String> RISKY_MCC =
      Set.of("electronics", "gift_cards", "crypto", "jewelry");

  private FeatureExtractor() {}

  public static float[] features(Transaction t, CardHistory history) {
    long ts = t.timestamp();
    int count1h = 0;
    int count24h = 0;
    double sum1h = 0;
    double sum24h = 0;
    long latest = Long.MIN_VALUE;
    for (CardHistory.Entry e : history.entries()) {
      if (e.timestamp() > ts - DAY && e.timestamp() <= ts) {
        count24h++;
        sum24h += e.amount();
        latest = Math.max(latest, e.timestamp());
        if (e.timestamp() > ts - HOUR) {
          count1h++;
          sum1h += e.amount();
        }
      }
    }
    double mean24h = count24h > 0 ? sum24h / count24h : 0.0;
    return new float[] {
      (float) Math.log1p(t.amount()),
      count1h,
      (float) sum1h,
      count24h,
      (float) (mean24h > 0 ? t.amount() / mean24h : 1.0),
      t.country().equals(t.cardCountry()) ? 0f : 1f,
      (ts / HOUR) % 24 < 6 ? 1f : 0f,
      RISKY_MCC.contains(t.merchantCategory()) ? 1f : 0f,
      (float) (count24h > 0 ? Math.min((ts - latest) / 1000.0, 86_400.0) : 86_400.0)
    };
  }
}

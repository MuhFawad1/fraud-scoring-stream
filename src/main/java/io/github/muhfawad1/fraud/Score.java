package io.github.muhfawad1.fraud;

/**
 * The decision for one transaction, written to the output topic.
 *
 * @param score fraud probability from the model, or -1 when the model could not score
 * @param fallback true when the decision came from the fail-safe rule, not the model
 * @param latencyMicros time spent computing features and scoring this transaction
 * @param scoredAt wall-clock time of the decision, in epoch milliseconds
 */
public record Score(
    String transactionId,
    String cardId,
    double score,
    Decision decision,
    String modelVersion,
    boolean fallback,
    long latencyMicros,
    long scoredAt) {}

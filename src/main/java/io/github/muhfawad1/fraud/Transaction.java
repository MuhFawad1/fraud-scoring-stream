package io.github.muhfawad1.fraud;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Locale;
import java.util.regex.Pattern;

/** A card transaction as it arrives on the input topic. */
public record Transaction(
    String transactionId,
    String cardId,
    long timestamp,
    double amount,
    String merchantCategory,
    String country,
    String cardCountry) {

  private static final Pattern ISO_COUNTRY = Pattern.compile("[A-Z]{2}");

  /** Parses and validates one event; anything malformed goes to the dead-letter topic. */
  public static Transaction fromJson(JsonNode n) {
    Transaction t =
        new Transaction(
            text(n, "transaction_id"),
            text(n, "card_id"),
            n.path("timestamp").asLong(-1),
            n.path("amount").asDouble(Double.NaN),
            text(n, "merchant_category").toLowerCase(Locale.ROOT),
            text(n, "country"),
            text(n, "card_country"));
    if (t.timestamp <= 0)
      throw new IllegalArgumentException("timestamp must be epoch milliseconds");
    if (!(t.amount > 0) || Double.isInfinite(t.amount)) {
      throw new IllegalArgumentException("amount must be a positive number");
    }
    if (!ISO_COUNTRY.matcher(t.country).matches()
        || !ISO_COUNTRY.matcher(t.cardCountry).matches()) {
      throw new IllegalArgumentException("countries must be ISO 3166 alpha-2 codes");
    }
    return t;
  }

  private static String text(JsonNode n, String field) {
    JsonNode v = n.get(field);
    if (v == null || !v.isTextual() || v.asText().isBlank()) {
      throw new IllegalArgumentException(field + " is required");
    }
    return v.asText();
  }
}

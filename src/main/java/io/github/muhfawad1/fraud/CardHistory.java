package io.github.muhfawad1.fraud;

import java.util.ArrayList;
import java.util.List;

/** A card's recent transactions (timestamp, amount), kept in arrival order for one day. */
public record CardHistory(List<Entry> entries) {

  public static final CardHistory EMPTY = new CardHistory(List.of());

  public record Entry(long timestamp, double amount) {}

  public CardHistory {
    entries = List.copyOf(entries);
  }

  /** Drops entries older than {@code retentionMs} before {@code timestamp}, then appends it. */
  public CardHistory with(long timestamp, double amount, long retentionMs) {
    List<Entry> kept = new ArrayList<>(entries.size() + 1);
    for (Entry e : entries) {
      if (e.timestamp() > timestamp - retentionMs) kept.add(e);
    }
    kept.add(new Entry(timestamp, amount));
    return new CardHistory(kept);
  }
}

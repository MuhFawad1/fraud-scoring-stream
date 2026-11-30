package io.github.muhfawad1.fraud;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serdes;

/** Compact binary state: a count, then (timestamp, amount) pairs. Read on every transaction. */
public final class CardHistorySerde {

  private CardHistorySerde() {}

  public static Serde<CardHistory> serde() {
    return Serdes.serdeFrom(
        (topic, h) -> {
          if (h == null) return null;
          ByteBuffer b = ByteBuffer.allocate(Integer.BYTES + h.entries().size() * 2 * Long.BYTES);
          b.putInt(h.entries().size());
          for (CardHistory.Entry e : h.entries()) b.putLong(e.timestamp()).putDouble(e.amount());
          return b.array();
        },
        (topic, bytes) -> {
          if (bytes == null) return null;
          ByteBuffer b = ByteBuffer.wrap(bytes);
          int n = b.getInt();
          List<CardHistory.Entry> entries = new ArrayList<>(n);
          for (int i = 0; i < n; i++)
            entries.add(new CardHistory.Entry(b.getLong(), b.getDouble()));
          return new CardHistory(entries);
        });
  }
}

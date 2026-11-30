package io.github.muhfawad1.fraud;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Events from model/train.py, with the features and score training computed for each. */
final class Fixtures {

  record Row(String json, Transaction transaction, float[] features, double score, int label) {}

  private Fixtures() {}

  static List<Row> parity() throws IOException {
    try (InputStream in = Fixtures.class.getResourceAsStream("/parity.jsonl")) {
      List<Row> rows = new ArrayList<>();
      for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
        if (line.isBlank()) continue;
        JsonNode n = Json.parse(line);
        JsonNode f = n.get("features");
        float[] features = new float[f.size()];
        for (int i = 0; i < f.size(); i++) features[i] = (float) f.get(i).asDouble();
        String event = Json.MAPPER.writeValueAsString(n.get("event"));
        rows.add(
            new Row(
                event,
                Transaction.fromJson(n.get("event")),
                features,
                n.get("score").asDouble(),
                n.get("label").asInt()));
      }
      return rows;
    }
  }
}

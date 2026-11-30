# ADR 0001: Card history lives in Kafka Streams state, not a separate feature store

- **Status:** Accepted
- **Date:** 2026-11-30

## Context

The best fraud signals are about a card's recent behaviour: how many payments in the last
hour, how this amount compares with the last day. They must be exact and current when the
payment is scored, within an authorisation's latency budget. A remote feature store adds a
network hop to every payment, plus a second system whose freshness must match the stream.

## Decision

- The stream re-keys transactions by card and repartitions on the key. Every card's
  payments then reach one partition and one task, in order.
- That task keeps the card's last 24 hours of (timestamp, amount) in a RocksDB state store,
  backed by a changelog topic, and computes features from it in process.
- Processing is exactly-once (`exactly_once_v2`). A crash never double-counts a payment in
  a card's history or emits two decisions for one transaction. The integration test
  asserts no duplicates against a real broker.
- Malformed events go to a dead-letter topic with the reason; they never stop the stream.

## Consequences

- Feature computation costs microseconds, and its result is exactly what the model saw in
  training (ADR 0002).
- The repartition topic adds one internal hop. If producers already key by card it is
  redundant, but keeping it makes correctness independent of every producer.
- When an instance fails, its cards' state is restored from the changelog. Standby
  replicas (`num.standby.replicas`) shorten that restore for production.
- History is per card and bounded to one day, so state size grows with active cards, not
  with time.

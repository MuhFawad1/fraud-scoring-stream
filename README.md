# fraud-scoring-stream: real-time card fraud scoring in Java

[![CI](https://github.com/MuhFawad1/fraud-scoring-stream/actions/workflows/ci.yml/badge.svg)](https://github.com/MuhFawad1/fraud-scoring-stream/actions/workflows/ci.yml)
![Java 25](https://img.shields.io/badge/java-25-007396)
![Kafka Streams 4.4](https://img.shields.io/badge/kafka%20streams-4.4-231F20)
![ONNX Runtime](https://img.shields.io/badge/onnx%20runtime-1.32-005CED)
[![Hugging Face model](https://img.shields.io/badge/Hugging%20Face-fraud--scoring--model-FFD21E)](https://huggingface.co/MuhFawad1/fraud-scoring-model)
[![License: MIT](https://img.shields.io/badge/license-MIT-green)](LICENSE)

**A reference implementation** of streaming fraud detection for card payments. Each
transaction is scored as it happens, from features over the card's recent history, and
given a decision: approve, review or decline. Scoring takes about 0.02 ms at p99.

```mermaid
flowchart LR
    T[(transactions)] --> P[parse + validate]
    P -->|malformed| D[(transactions-dead-letter)]
    P --> K[re-key by card<br/>repartition]
    K --> S["score (per card, in order)<br/>features from 24h history<br/>ONNX Runtime, in process"]
    S <--> H[(card-history<br/>RocksDB + changelog)]
    S --> O[(transaction-scores)]
    S -.-> M[/metrics: latency p99,<br/>decisions, fallbacks/]
```

- **Kafka Streams** with exactly-once processing. Each card's last 24 hours lives in a
  fault-tolerant state store on the card's own partition
  ([ADR 0001](docs/adr/0001-state-in-kafka-streams.md)).
- **One feature contract, two implementations.** Python trains, Java serves, and a parity
  test replays the training events through the Java code. Features match training exactly,
  and Java ONNX scores match scikit-learn within 1e-5
  ([ADR 0002](docs/adr/0002-one-feature-contract-proven-by-parity.md)).
- **In-process ONNX Runtime**, with no network hop to a model server. A 10 ms p99 budget
  is tracked as a Micrometer timer with SLO buckets
  ([ADR 0003](docs/adr/0003-in-process-onnx-scoring.md)).
- **Decisions from operations.** Review takes the top 1% of traffic, which analysts can
  work. Decline needs at least 90% precision. A failing model sends payments to review,
  never to approve or decline ([ADR 0004](docs/adr/0004-thresholds-and-fail-safe.md)).

## The model

Gradient-boosted trees trained by [model/train.py](model/train.py) on synthetic card
traffic. Legitimate behaviour includes trips abroad, night owls and shopping sprees.
Fraud includes daytime domestic takeovers and card testing: tiny payments minutes apart
before large ones. Results on the held-out final six days ([model card](docs/model-card.md)):

| Metric | Value |
|---|---|
| ROC AUC | 0.9925 |
| Average precision | 0.773 |
| Fraud caught by review or decline (top 1% of traffic) | 85.1%, at 40.1% precision |
| Fraud declined automatically (precision >= 90%) | 64.9% |
| ONNX vs scikit-learn scores | within 1e-5, asserted at export (5.6e-7 on arm64, 1.2e-6 on x86-64) |

The model is published on Hugging Face as
[MuhFawad1/fraud-scoring-model](https://huggingface.co/MuhFawad1/fraud-scoring-model) (tag `fraud-v1`),
with this repository's parity fixture and a script that checks a download against it. The file
there is byte-identical to `src/main/resources/model/fraud-v1.onnx`. To run the service with it,
download it and set `MODEL_PATH`.

The data is synthetic, so these numbers show the pipeline working, not real-world fraud
performance. Training is deterministic. CI retrains on Linux and compares the result with the committed
artifacts, which were trained on macOS:

- the model card must be identical
- the model must have the same trees and metadata, with parameters and predictions within
  1e-6
- the parity fixture's features must be identical, with scores within 1e-9

On Linux the retrained model's structure, metadata, parameters and predictions match the
committed macOS model exactly, with a difference of 0. The ONNX files still differ byte for
byte in serialization. scikit-learn's own scores differ by at most 2.2e-16 between the two
architectures.

## Features

Computed in [FeatureExtractor.java](src/main/java/io/github/muhfawad1/fraud/FeatureExtractor.java),
in the order the model expects:

| Feature | Meaning |
|---|---|
| `amount_log` | ln(1 + amount) |
| `txn_count_1h`, `amount_sum_1h` | the card's earlier transactions in the last hour, and their total |
| `txn_count_24h` | earlier transactions in the last day |
| `amount_ratio_24h` | amount compared with the card's mean over the last day |
| `foreign` | merchant country differs from the card's country |
| `night` | 00:00 to 05:59 UTC |
| `risky_mcc` | electronics, gift cards, crypto, jewellery |
| `seconds_since_last` | since the card's previous transaction, capped at a day |

The model's ONNX metadata carries this list. The service refuses to start with a model
trained on any other.

## What the tests prove

| Test | Proves |
|---|---|
| `ParityTest` | Over 2,000 training events replayed through Java: features equal training's (relative 1e-6); ONNX scores equal scikit-learn's (1e-5) |
| `FraudTopologyTest` | The whole topology without a broker. Every event is scored as in training, through the state store, keyed by card. A burst of ordinary-looking payments escalates from approve to decline because of the card's history: the same last payment on a quiet card is approved. Malformed events go to the dead-letter topic with the reason |
| `FraudModelTest` | Version and thresholds come from the model's metadata. A model with another feature list is refused |
| `LatencyBudgetTest` | p99 of features plus inference under 5 ms over 20,000 transactions. It measured 0.019 ms (p50 0.009 ms) on an Apple M-series laptop |
| `ScoringKafkaIT` | Against a real Kafka 4.4 broker (Testcontainers), with exactly-once: 300 transactions in, 300 scores out with no duplicates, and the malformed one dead-lettered |

The container image was also run against a Kafka broker. It became ready, scored the
events and dead-lettered the malformed one, and `/metrics` showed the decision counts and
the latency timer. That run caught a state directory that did not exist in the distroless
image.

## Run it

```bash
make test                     # format check, compile with -Werror, unit + Kafka integration tests (Docker)
make model                    # retrain and re-export the model and fixtures (uv)
make image                    # jar + container image
```

Configuration is through environment variables:

| Variable | Default |
|---|---|
| `BOOTSTRAP_SERVERS` | `localhost:9092` |
| `INPUT_TOPIC` / `OUTPUT_TOPIC` / `DEAD_LETTER_TOPIC` | `transactions` / `transaction-scores` / `transactions-dead-letter` |
| `APPLICATION_ID` | `fraud-scoring` |
| `STATE_DIR` | `/tmp/fraud-scoring` (a volume on Kubernetes) |
| `STREAM_THREADS` | `2` |
| `MODEL_PATH` | the model in the jar |
| `METRICS_PORT` | `9090` (`/metrics`, `/healthz`, `/readyz`) |

An input event:

```json
{"transaction_id": "txn_0000527", "card_id": "card_00010", "timestamp": 1767312345000,
 "amount": 42.5, "merchant_category": "grocery", "country": "US", "card_country": "US"}
```

Its score:

```json
{"transaction_id": "txn_0000527", "card_id": "card_00010", "score": 0.000246, "decision": "APPROVE",
 "model_version": "fraud-v1", "fallback": false, "latency_micros": 21, "scored_at": 1767312345012}
```

Deploy with [deploy/kubernetes/fraud-scoring-stream.yaml](deploy/kubernetes/fraud-scoring-stream.yaml):

- restricted security context, read-only root file system
- state on a volume
- a PodDisruptionBudget

Releases publish a multi-arch image, `ghcr.io/muhfawad1/fraud-scoring-stream`, signed
keylessly with Sigstore and with an SBOM and provenance.

## Design decisions

| ADR | Decision |
|---|---|
| [0001](docs/adr/0001-state-in-kafka-streams.md) | Card history lives in Kafka Streams state, not a separate feature store |
| [0002](docs/adr/0002-one-feature-contract-proven-by-parity.md) | One feature contract, two implementations, proven equal by a parity test |
| [0003](docs/adr/0003-in-process-onnx-scoring.md) | Score in process with ONNX Runtime, not through a model server |
| [0004](docs/adr/0004-thresholds-and-fail-safe.md) | Thresholds come from operations; failures send payments to review |

## Layout

```text
src/main/java/io/github/muhfawad1/fraud/
  FraudTopology.java      parse, dead-letter, re-key by card, score, emit
  ScoringProcessor.java   state store, features, model, decision, metrics, fail-safe
  FeatureExtractor.java   the serving half of the feature contract
  FraudModel.java         ONNX Runtime session; version, features and thresholds from metadata
  App.java                configuration, exactly-once, metrics and health on :9090
model/train.py            synthetic data, training, ONNX export, parity fixture, model card
src/test/                 parity, topology, model, latency and Kafka integration tests
deploy/kubernetes/        Deployment, PodDisruptionBudget, metrics Service
```

## Roadmap

- Avro or Protobuf with a schema registry instead of JSON on the topics.
- Model canaries: a new version on a subset of partitions, compared on decision mix
  before full rollout.
- Reason codes per decision (feature contributions) for analysts and customer service.
- Merchant-level velocity features through a second, merchant-keyed sub-topology.
- Alerts in monitoring-observability-stack on fallbacks and on decision-mix drift.

## License

[MIT](LICENSE)

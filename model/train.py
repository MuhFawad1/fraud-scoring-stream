"""Train the fraud model on synthetic card transactions and export it for the Java stream.

    uv run python train.py

Writes:
    ../src/main/resources/model/fraud-v1.onnx   the model; feature names, thresholds and version in its metadata
    ../src/test/resources/parity.jsonl          events in arrival order, with the features and score
                                                this script computes, which the Java tests must reproduce
    ../docs/model-card.md                       data, features, metrics and thresholds

The data is synthetic: card spending with per-card habits that sometimes look risky, and
fraud that sometimes looks normal (see generate()).
"""

from __future__ import annotations

import json
import math
from dataclasses import dataclass
from pathlib import Path

import numpy as np
import onnx
import onnxruntime as ort
from skl2onnx import to_onnx
from sklearn.ensemble import GradientBoostingClassifier
from sklearn.metrics import average_precision_score, precision_recall_curve, roc_auc_score

SEED = 7
VERSION = "fraud-v1"
HOUR, DAY = 3_600_000, 86_400_000
RISKY_MCC = {"electronics", "gift_cards", "crypto", "jewelry"}
MCC = ["grocery", "restaurants", "transport", "fuel", "pharmacy", "clothing", "travel", "electronics", "gift_cards", "jewelry", "crypto"]
COUNTRIES = ["US", "GB", "DE", "FR", "ES", "PT", "NL", "IE", "CA", "MX"]

# The contract with the Java FeatureExtractor. Order matters: it is the model's input.
FEATURES = [
    "amount_log",  # ln(1 + amount)
    "txn_count_1h",  # earlier transactions on the card in the last hour
    "amount_sum_1h",  # their total amount
    "txn_count_24h",  # earlier transactions in the last 24 hours
    "amount_ratio_24h",  # amount / mean of those, 1.0 when there are none
    "foreign",  # 1 when the merchant country differs from the card's country
    "night",  # 1 between 00:00 and 05:59 UTC
    "risky_mcc",  # 1 for electronics, gift cards, crypto, jewelry
    "seconds_since_last",  # since the card's previous transaction, capped at one day
]


@dataclass
class Event:
    transaction_id: str
    card_id: str
    timestamp: int
    amount: float
    merchant_category: str
    country: str
    card_country: str
    label: int = 0

    def payload(self) -> dict[str, object]:
        return {k: v for k, v in self.__dict__.items() if k != "label"}


class FeatureState:
    """Per-card history of (timestamp, amount) within the last day, as the Java state store keeps it."""

    def __init__(self) -> None:
        self.history: dict[str, list[tuple[int, float]]] = {}

    def features(self, e: Event) -> list[float]:
        prior = [(ts, amt) for ts, amt in self.history.get(e.card_id, []) if e.timestamp - DAY < ts <= e.timestamp]
        last_hour = [amt for ts, amt in prior if ts > e.timestamp - HOUR]
        mean_24h = sum(amt for _, amt in prior) / len(prior) if prior else 0.0
        latest = max((ts for ts, _ in prior), default=None)
        f = [
            math.log1p(e.amount),
            float(len(last_hour)),
            float(sum(last_hour)),
            float(len(prior)),
            e.amount / mean_24h if mean_24h > 0 else 1.0,
            1.0 if e.country != e.card_country else 0.0,
            1.0 if (e.timestamp // HOUR) % 24 < 6 else 0.0,
            1.0 if e.merchant_category in RISKY_MCC else 0.0,
            min((e.timestamp - latest) / 1000.0, 86_400.0) if latest is not None else 86_400.0,
        ]
        kept = [(ts, amt) for ts, amt in self.history.get(e.card_id, []) if ts > e.timestamp - DAY]
        self.history[e.card_id] = [*kept, (e.timestamp, e.amount)]
        return [float(np.float32(x)) for x in f]  # the model sees float32, as in Java


def generate(rng: np.random.Generator, cards: int = 4000, days: int = 30) -> list[Event]:
    """Legitimate habits that resemble fraud (travel, night owls, shopping sprees, electronics)
    and fraud that resembles normal use (daytime, domestic, card testing with tiny amounts)."""
    start = 1_767_225_600_000  # 2026-01-01T00:00:00Z
    events: list[Event] = []

    def add(card: str, ts: int, amount: float, mcc: str, country: str, home: str, label: int = 0) -> None:
        events.append(Event("", card, ts, round(max(amount, 0.5), 2), mcc, country, home, label))

    for c in range(cards):
        card, home = f"card_{c:05d}", str(COUNTRIES[rng.integers(len(COUNTRIES))])
        typical = rng.lognormal(3.2, 0.6)  # this card's usual spend
        night_owl = rng.random() < 0.10
        trip = (int(rng.integers(days)), int(rng.integers(2, 7))) if rng.random() < 0.15 else None
        trip_country = str(rng.choice([x for x in COUNTRIES if x != home]))
        for _ in range(rng.poisson(days * 1.8)):
            day = int(rng.integers(days))
            hour = int(rng.normal(2 if night_owl else 14, 3.5)) % 24
            ts = start + day * DAY + hour * HOUR + int(rng.integers(HOUR))
            abroad = (trip is not None and trip[0] <= day < trip[0] + trip[1]) or rng.random() < 0.02
            mcc = MCC[rng.integers(8)]  # includes electronics at normal prices
            add(card, ts, rng.lognormal(math.log(typical), 0.6), mcc, trip_country if abroad else home, home)
        if rng.random() < 0.10:  # a legitimate shopping spree
            ts = start + int(rng.integers(days)) * DAY + int(rng.integers(10, 18)) * HOUR
            for _ in range(int(rng.integers(3, 8))):
                ts += int(rng.integers(300_000, 2_400_000))
                add(card, ts, typical * rng.uniform(1, 4), str(rng.choice(["clothing", "electronics", "restaurants"])), home, home)
        if rng.random() < 0.06:  # a compromised card
            ts = start + int(rng.integers(days)) * DAY + int(rng.integers(24)) * HOUR
            country = str(rng.choice([x for x in COUNTRIES if x != home])) if rng.random() < 0.6 else home
            if rng.random() < 0.4:  # card testing: tiny amounts first
                for _ in range(int(rng.integers(2, 6))):
                    ts += int(rng.integers(20_000, 300_000))
                    add(card, ts, rng.uniform(0.5, 3.0), str(rng.choice(["gift_cards", "clothing", "electronics"])), country, home, 1)
            for _ in range(int(rng.integers(1, 6))):
                ts += int(rng.integers(30_000, 1_800_000))
                mcc = str(rng.choice(sorted(RISKY_MCC))) if rng.random() < 0.7 else MCC[rng.integers(7)]
                add(card, ts, typical * rng.uniform(1.5, 10), mcc, country, home, 1)
    events.sort(key=lambda e: e.timestamp)
    for i, e in enumerate(events):
        e.transaction_id = f"txn_{i:07d}"
    return events


def main() -> None:
    rng = np.random.default_rng(SEED)
    events = generate(rng)
    state = FeatureState()
    X = np.array([state.features(e) for e in events], dtype=np.float32)
    y = np.array([e.label for e in events])
    split = int(len(events) * 0.8)  # by time: train on the first 24 days, test on the rest

    model = GradientBoostingClassifier(n_estimators=200, max_depth=3, learning_rate=0.1, random_state=SEED)
    model.fit(X[:split], y[:split])
    scores = model.predict_proba(X[split:])[:, 1]
    precision, recall, thresholds = precision_recall_curve(y[split:], scores)
    # Thresholds follow fraud operations, not a metric: analysts can review about 1% of
    # traffic, and an automatic decline needs at least 90% precision.
    review = float(np.quantile(scores, 0.99))
    precise = [t for p, t in zip(precision[:-1], thresholds, strict=True) if p >= 0.90]
    decline = float(min(precise)) if precise else 1.0
    review = min(review, decline)
    onx = to_onnx(model, X[:1], options={id(model): {"zipmap": False}}, target_opset=17)
    onx.graph.input[0].name = "features"
    for node in onx.graph.node:
        node.input[:] = ["features" if i == "X" else i for i in node.input]
    meta = {"version": VERSION, "features": ",".join(FEATURES), "review_threshold": f"{review:.6f}", "decline_threshold": f"{decline:.6f}"}
    for k, v in meta.items():
        onx.metadata_props.add(key=k, value=v)
    onnx.checker.check_model(onx)

    root = Path(__file__).resolve().parents[1]
    model_path = root / "src/main/resources/model/fraud-v1.onnx"
    model_path.parent.mkdir(parents=True, exist_ok=True)
    model_path.write_bytes(onx.SerializeToString())

    # A copy whose metadata lists the features in another order: the Java service must refuse it.
    wrong = onnx.ModelProto()
    wrong.CopyFrom(onx)
    for prop in wrong.metadata_props:
        if prop.key == "features":
            prop.value = ",".join(reversed(FEATURES))
    (root / "src/test/resources").mkdir(parents=True, exist_ok=True)
    (root / "src/test/resources/model-wrong-features.onnx").write_bytes(wrong.SerializeToString())

    # Training/serving parity: ONNX Runtime must match scikit-learn before anything ships.
    session = ort.InferenceSession(str(model_path))
    onnx_scores = session.run(None, {"features": X[split:]})[1][:, 1]
    gap = float(np.max(np.abs(onnx_scores - scores)))
    assert gap < 1e-5, f"ONNX and scikit-learn disagree by {gap}"

    # Parity fixture for the Java tests: every event of 40 cards, fraud cards included.
    fraud_cards = sorted({e.card_id for e in events if e.label})[:10]
    other_cards = sorted({e.card_id for e in events} - set(fraud_cards))[:30]
    chosen = set(fraud_cards + other_cards)
    fixture_state = FeatureState()
    fixture = root / "src/test/resources/parity.jsonl"
    fixture.parent.mkdir(parents=True, exist_ok=True)
    with fixture.open("w") as f:
        for e in events:
            if e.card_id not in chosen:
                continue
            feats = fixture_state.features(e)
            score = float(model.predict_proba(np.array([feats], dtype=np.float32))[0, 1])
            f.write(json.dumps({"event": e.payload(), "features": feats, "score": score, "label": e.label}) + "\n")

    auc, ap = roc_auc_score(y[split:], scores), average_precision_score(y[split:], scores)
    yt = y[split:]
    flagged, declined = scores >= review, scores >= decline
    review_recall = float((flagged & (yt == 1)).sum() / max(yt.sum(), 1))
    review_precision = float((flagged & (yt == 1)).sum() / max(flagged.sum(), 1))
    decline_recall = float((declined & (yt == 1)).sum() / max(yt.sum(), 1))
    card = f"""# Model card: {VERSION}

Gradient-boosted trees (scikit-learn `GradientBoostingClassifier`, 200 trees of depth 3),
exported to ONNX (opset 17) and scored in Java with ONNX Runtime.

**Data:** synthetic. {len(events):,} transactions on 1,500 cards over 30 days, with
{int(y.sum())} fraudulent ({y.mean():.2%}). Legitimate behaviour includes what looks
risky: trips abroad, night owls, shopping sprees, electronics. Fraud includes what looks
normal: daytime and domestic takeovers, and card testing (tiny payments minutes apart
before larger ones).
Training uses the first 24 days, and the metrics below come from the last 6, so the
model is always tested on transactions later than any it learned from.

**Features** (the contract with `FeatureExtractor.java`, in input order):
{chr(10).join(f"{i}. `{n}`" for i, n in enumerate(FEATURES))}

**Test metrics** ({len(scores):,} transactions, {int(y[split:].sum())} fraudulent):

| Metric | Value |
|---|---|
| ROC AUC | {auc:.4f} |
| Average precision | {ap:.4f} |
| Review threshold (top 1% of traffic) | {review:.4f} |
| Fraud caught at review or above (recall) | {review_recall:.2%} |
| Precision at review or above | {review_precision:.2%} |
| Decline threshold (precision >= 90%) | {decline:.4f} |
| Fraud declined automatically (recall) | {decline_recall:.2%} |
| Share of traffic sent to review or decline | {flagged.mean():.2%} |
| ONNX vs scikit-learn scores on the test period | within 1e-5 (asserted at export) |

**Limits:** synthetic data teaches the injected patterns, not real fraud. Use the
pipeline, not this model, as the reference.
"""
    (root / "docs").mkdir(exist_ok=True)
    (root / "docs/model-card.md").write_text(card)
    print(card)


if __name__ == "__main__":
    main()

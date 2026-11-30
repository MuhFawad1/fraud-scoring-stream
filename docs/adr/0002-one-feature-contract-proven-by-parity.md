# ADR 0002: One feature contract, two implementations, proven equal by a parity test

- **Status:** Accepted
- **Date:** 2026-11-30

## Context

The model is trained in Python and served in Java. Training/serving skew is a common and
silent failure in production ML: the two sides compute a feature differently, and the
model's accuracy quietly drops. Examples are an off-by-one window boundary, another
summation order, or a currency read as a string.

## Decision

- The features are defined once, in `model/train.py` (`FeatureState`), and implemented
  again in `FeatureExtractor.java`. The window boundaries, the order and even the
  summation order match.
- Training writes `parity.jsonl`: over 2,000 events from 40 cards in arrival order, fraud
  included, each with the features and the scikit-learn score that training computed.
- `ParityTest` replays those events through the Java code. The features must match to a
  relative 1e-6, and the Java ONNX score must match scikit-learn to 1e-5.
  `FraudTopologyTest` repeats the score check through the real topology and state store.
- The ONNX file carries its feature list, version and thresholds as metadata. The service
  refuses to start if that list differs from what the build computes, and a test proves
  it with a deliberately mislabelled model.
- CI retrains from `model/train.py` on Linux and compares the result with the committed
  artifacts, trained on macOS:
  - the model card must be identical
  - the model must have identical metadata and tree structure, with split thresholds,
    leaf values and predictions within 1e-6
  - the fixture's features must be identical, with scores within 1e-9

  Measured on CI, the Linux retrain matches the macOS model exactly: structure,
  metadata, parameters and predictions, with a difference of 0. The files still differ
  in serialization, so a byte comparison would be a false alarm. scikit-learn's scores
  differ by at most 2.2e-16 between the two architectures.

## Consequences

- A change to either side's features fails a test before it reaches a payment.
- A new feature means changing both sides and retraining, then committing all three
  artifacts together. That is deliberate friction.
- ONNX Runtime and scikit-learn agree within 1e-5 on the held-out set, asserted at export.
  Measured: 5.6e-7 on arm64 and 1.2e-6 on x86-64.

# ADR 0003: Score in process with ONNX Runtime, not through a model server

- **Status:** Accepted
- **Date:** 2026-11-30

## Context

A card authorisation has a total budget of a few hundred milliseconds across many
systems, and fraud scoring gets a small share of it. A model server would add a network
call, its own scaling, and a failure mode: what happens to the payment when the call
times out?

## Decision

- The model is an ONNX file, loaded once per instance with ONNX Runtime's Java API and
  run on the stream thread.
- The scoring path (features plus inference) has a budget of 10 ms at p99, recorded in
  the `fraud.scoring.latency` timer, with SLO buckets at 1, 5 and 10 ms. A test asserts
  under 5 ms at p99 over 20,000 transactions. It measures about 0.02 ms on a laptop, and
  CI records its own number in the job summary.
- The model ships in the jar by default. `MODEL_PATH` loads another file without a
  rebuild, as long as its metadata matches the build's features (ADR 0002).

## Consequences

- No network hop, no separate service to scale, and nothing to time out between the
  stream and the model.
- A model update is a deployment of the stream, or of a new file at `MODEL_PATH`, rolled
  instance by instance like any other change. A canary on one instance's partitions is
  the natural next step.
- Very large models (deep networks needing GPUs) would not fit this design. Gradient-boosted
  trees, the usual choice for tabular fraud features, fit comfortably.

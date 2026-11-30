# ADR 0004: Thresholds come from operations; failures send payments to review

- **Status:** Accepted
- **Date:** 2026-11-30

## Context

A fraud score is only useful through its decisions. Declining a good customer loses the
sale and often the customer. Reviewing too many payments overwhelms the analysts. A
broken model must neither approve everything nor decline everything.

## Decision

- Three decisions: approve, review and decline. The thresholds are set from operating
  constraints on held-out data, and stored in the model:
  - **review:** the top 1% of traffic, about what an analyst team can work
  - **decline:** the lowest score with at least 90% precision, so automatic declines are
    rarely wrong
- When the model throws, the payment goes to **review** with `fallback: true` and score
  -1, and `fraud.model.fallbacks` counts it. A broken model costs analyst time, not
  customers or losses.
- Every decision is counted (`fraud.decisions{decision=...}`). A shift in the mix is the
  first sign of drift or an attack.

## Consequences

- On the synthetic test period, review catches 85% of fraud at 40% precision. Decline
  stops 65% automatically at 90% precision or better (model card).
- Thresholds change with a model, never by hand-editing code. A new threshold policy is a
  new model version.
- An alert on `fraud_model_fallbacks_total` rising, or on a decision-mix shift, belongs
  in the monitoring stack.

# Model card: fraud-v1

Gradient-boosted trees (scikit-learn `GradientBoostingClassifier`, 200 trees of depth 3),
exported to ONNX (opset 17) and scored in Java with ONNX Runtime.

**Data:** synthetic. 219,553 transactions on 1,500 cards over 30 days, with
1024 fraudulent (0.47%). Legitimate behaviour includes what looks
risky: trips abroad, night owls, shopping sprees, electronics. Fraud includes what looks
normal: daytime and domestic takeovers, and card testing (tiny payments minutes apart
before larger ones).
Training uses the first 24 days, and the metrics below come from the last 6, so the
model is always tested on transactions later than any it learned from.

**Features** (the contract with `FeatureExtractor.java`, in input order):
0. `amount_log`
1. `txn_count_1h`
2. `amount_sum_1h`
3. `txn_count_24h`
4. `amount_ratio_24h`
5. `foreign`
6. `night`
7. `risky_mcc`
8. `seconds_since_last`

**Test metrics** (43,911 transactions, 208 fraudulent):

| Metric | Value |
|---|---|
| ROC AUC | 0.9925 |
| Average precision | 0.7730 |
| Review threshold (top 1% of traffic) | 0.0203 |
| Fraud caught at review or above (recall) | 85.10% |
| Precision at review or above | 40.14% |
| Decline threshold (precision >= 90%) | 0.6647 |
| Fraud declined automatically (recall) | 64.90% |
| Share of traffic sent to review or decline | 1.00% |
| ONNX vs scikit-learn scores on the test period | within 1e-5 (asserted at export) |

**Limits:** synthetic data teaches the injected patterns, not real fraud. Use the
pipeline, not this model, as the reference.

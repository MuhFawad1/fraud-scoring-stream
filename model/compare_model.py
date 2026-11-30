"""Compare a retrained ONNX model with the committed one.

Retraining gives the same model on every machine (on CI, a Linux retrain matches the
committed macOS model with a parameter and prediction difference of 0), but the ONNX
files differ in serialization, so comparing bytes would be a false alarm. The models must
be the same model: identical metadata (version, features, thresholds), identical tree
structure, split thresholds and leaf values within 1e-6, and predictions within 1e-6.

    uv run python compare_model.py committed.onnx retrained.onnx fixture.jsonl
"""

import json
import sys

import numpy as np
import onnx
import onnxruntime as ort
from onnx import helper


def tree_attributes(model: onnx.ModelProto) -> dict[str, object]:
    [node] = [n for n in model.graph.node if n.op_type.startswith("TreeEnsemble")]
    return {a.name: helper.get_attribute_value(a) for a in node.attribute}


def main(committed: str, retrained: str, fixture: str) -> None:
    a, b = onnx.load(committed), onnx.load(retrained)
    meta = lambda m: {p.key: p.value for p in m.metadata_props}  # noqa: E731
    assert meta(a) == meta(b), f"metadata differs: {meta(a)} vs {meta(b)}"

    ta, tb = tree_attributes(a), tree_attributes(b)
    assert ta.keys() == tb.keys(), "tree attributes differ"
    worst_param = 0.0
    for name in ta:
        va, vb = ta[name], tb[name]
        if isinstance(va, list) and va and isinstance(va[0], float):
            diff = np.max(np.abs(np.array(va) - np.array(vb)) / np.maximum(1.0, np.abs(np.array(va))))
            worst_param = max(worst_param, float(diff))
            assert diff < 1e-6, f"{name} differs by {diff}"
        else:
            assert va == vb, f"tree structure differs in {name}"

    X = np.array([json.loads(line)["features"] for line in open(fixture)], dtype=np.float32)
    pa = ort.InferenceSession(committed).run(None, {"features": X})[1][:, 1]
    pb = ort.InferenceSession(retrained).run(None, {"features": X})[1][:, 1]
    worst_score = float(np.max(np.abs(pa - pb)))
    assert worst_score < 1e-6, f"predictions differ by {worst_score}"
    print(f"same model: identical structure and metadata; parameters within {worst_param:.1e}, predictions within {worst_score:.1e}")


if __name__ == "__main__":
    main(*sys.argv[1:])

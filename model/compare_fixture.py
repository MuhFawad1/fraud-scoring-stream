"""Compare a regenerated parity fixture with the committed one.

Training is deterministic, but scikit-learn's scores differ in the last digits between CPU
architectures (at most 2.2e-16 between macOS arm64 and Linux x86-64). Events, labels and
features must be identical; scores must agree to 1e-9.

    uv run python compare_fixture.py committed.jsonl ../src/test/resources/parity.jsonl
"""

import json
import sys


def main(committed: str, regenerated: str) -> None:
    a = [json.loads(line) for line in open(committed)]
    b = [json.loads(line) for line in open(regenerated)]
    assert len(a) == len(b), f"{len(a)} committed rows, {len(b)} regenerated"
    worst = 0.0
    for i, (x, y) in enumerate(zip(a, b, strict=True)):
        assert x["event"] == y["event"] and x["label"] == y["label"], f"row {i}: event or label differs"
        assert x["features"] == y["features"], f"row {i}: features differ"
        worst = max(worst, abs(x["score"] - y["score"]))
    assert worst < 1e-9, f"scores differ by up to {worst}"
    print(f"{len(a)} rows identical; scores agree within {worst:.1e}")


if __name__ == "__main__":
    main(*sys.argv[1:])

import json
import sys

with open(sys.argv[1], encoding="utf-8") as report:
    results = json.load(report)

if not isinstance(results, list):
    raise SystemExit("benchmark report must be a JSON array")

print("| Benchmark | Score | Error | Unit |")
print("|---|---:|---:|---|")
for item in results:
    metric = item.get("primaryMetric", {})
    name = item.get("benchmark", "").split(".")[-1]
    score = metric.get("score")
    error = metric.get("scoreError", 0)
    unit = metric.get("scoreUnit")
    score_text = f"{score:,.3f}" if isinstance(score, (int, float)) else str(score)
    error_text = f"{error:,.3f}" if isinstance(error, (int, float)) else str(error)
    print(f"| `{name}` | {score_text} | {error_text} | {unit} |")

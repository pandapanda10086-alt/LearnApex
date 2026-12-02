"""Synthetic-only smoke for time-split recommendation and equal-length assessment comparisons."""
import hashlib
import json
from math import log2
from statistics import mean

from assessment import build
from recommend import train

TRAINS = {
    "a": ["1", "2"], "b": ["1", "2", "3"], "c": ["1", "2", "3"],
    "d": ["2", "4"], "e": ["4", "5"], "f": ["4", "5", "6"],
}
HOLDOUT = {"a": {"3"}, "d": {"5"}, "e": {"6"}, "new": {"1"}}


def recommendation():
    events = [{"user": user, "course": course, "progress": 100}
              for user, courses in TRAINS.items() for course in courses]
    model = train(events)
    catalog = set(model["popular"])
    output = {}
    for mode in ("popular", "userCf", "itemCf", "fusion"):
        scores = []
        shown = set()
        cold = []
        for user, truth in HOLDOUT.items():
            scores_by_item = model["scores"].get(user, {})
            denominators = {key: max((row[key] for row in scores_by_item.values()), default=0)
                            for key in ("userCf", "itemCf")}

            def rank(course):
                values = scores_by_item.get(course, {})
                adjusted = {key: values.get(key, 0) / (limit or 1) for key, limit in denominators.items()}
                signal = sum(adjusted.values()) if mode == "fusion" else adjusted.get(mode, 0)
                return -signal, -model["popular"][course], course

            items = sorted(catalog - set(TRAINS.get(user, [])), key=rank)[:10]
            relevant = [item in truth for item in items]
            shown.update(items)
            dcg = sum(hit / log2(index + 2) for index, hit in enumerate(relevant))
            ideal = sum(1 / log2(index + 2) for index in range(min(10, len(truth))))
            scores.append((sum(relevant) / 10, sum(relevant) / len(truth), dcg / ideal, int(any(relevant))))
            if user not in TRAINS:
                cold.append(scores[-1][2])
        precision, recall, ndcg, hit_rate = map(mean, zip(*scores))
        output[mode] = {
            "precision@10": round(precision, 4), "recall@10": round(recall, 4),
            "ndcg@10": round(ndcg, 4), "hit_rate@10": round(hit_rate, 4), "coverage": round(len(shown) / len(catalog), 4),
            "cold_ndcg@10": round(mean(cold), 4),
        }
    return output


def assessment():
    bank = [{"id": str(i), "difficulty": i, "groups": [[i]]} for i in range(1, 6)]
    cases = [{1, 2, 3, 4, 5}, set(), {1, 2}, {2, 4}, {1, 3, 5}, {3, 4, 5}]
    digest = hashlib.sha256(json.dumps(bank).encode()).hexdigest()
    results = {}
    for mode in ("fixed", "adaptive"):
        tree = build(bank, 3, digest, mode.upper())["tree"]
        outcomes = {point: [] for point in range(1, 6)}
        for mastery in cases:
            node = tree
            answers = {}
            for _ in range(3):
                question = int(node["id"])
                correct = question in mastery
                answers[question] = correct
                node = node["correct" if correct else "incorrect"]
            for point, outcome in outcomes.items():
                outcome.append((point in mastery, answers.get(point)))
        pairs = [pair for point in outcomes.values() for pair in point]
        def f1(rows):
            tp = sum(truth and pred is True for truth, pred in rows)
            fp = sum(not truth and pred is True for truth, pred in rows)
            fn = sum(truth and pred is not True for truth, pred in rows)
            return 2 * tp / (2 * tp + fp + fn) if tp + fp + fn else 0
        results[mode] = {
            "questions_per_attempt": 3,
            "observed_coverage": round(sum(pred is not None for _, pred in pairs) / len(pairs), 4),
            "accuracy_unknown_counted_as_miss": round(sum(truth == pred for truth, pred in pairs) / len(pairs), 4),
            "macro_positive_f1": round(mean(f1(rows) for rows in outcomes.values()), 4),
        }
    return results


if __name__ == "__main__":
    print(json.dumps({"sample": "synthetic-only", "recommendation": recommendation(),
                      "assessment": assessment()}, indent=2))

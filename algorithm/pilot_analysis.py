"""Evaluate frozen, de-identified pilot results without network access."""
import argparse
import hashlib
import json
from collections import defaultdict
from pathlib import Path
from statistics import mean, median


def ratio(numerator, denominator):
    return numerator / denominator if denominator else None


def assessment(rows):
    reports = {}
    for mode in ("FIXED", "ADAPTIVE"):
        cohort = [row for row in rows if row["mode"] == mode]
        scores = defaultdict(lambda: [0, 0, 0])
        observed = labels = unknown = 0
        for attempt in cohort:
            prediction = attempt.get("prediction", {})
            for point, truth in attempt.get("truth", {}).items():
                labels += 1
                estimated = prediction.get(point)
                if estimated is None:
                    unknown += 1
                    continue
                observed += 1
                scores[point][0] += int(truth and estimated)
                scores[point][1] += int(not truth and estimated)
                scores[point][2] += int(truth and not estimated)
        f1 = [ratio(2 * true, 2 * true + false + missed) for true, false, missed in scores.values()]
        defined = [value for value in f1 if value is not None]
        duration = [row["durationSeconds"] for row in cohort if row.get("durationSeconds") is not None]
        questions = [row["questions"] for row in cohort if row.get("questions") is not None]
        reports[mode] = {
            "attempts": len(cohort), "meanQuestions": mean(questions) if questions else None,
            "medianDurationSeconds": median(duration) if duration else None,
            "missingDuration": len(cohort) - len(duration), "observedLabels": observed,
            "missingOrUnknownLabels": unknown, "coverage": ratio(observed, labels),
            "macroF1AmongKnownPredictions": mean(defined) if defined else None,
            "pointsWithDefinedF1": len(defined),
        }
    return reports


def discrimination(rows):
    by_question = defaultdict(list)
    for row in rows:
        if row.get("anchor"):
            by_question[row["question"]].append(row)
    result = {}
    for question, observations in sorted(by_question.items()):
        ordered = sorted(observations, key=lambda row: (row["scoreExcludingItem"], row["user"]))
        gap = int(len(ordered) * .27)
        value = None
        if gap and ordered[gap-1]["scoreExcludingItem"] < ordered[-gap]["scoreExcludingItem"]:
            value = mean(row["correct"] for row in ordered[-gap:]) - mean(row["correct"] for row in ordered[:gap])
        result[question] = {"n": len(ordered), "groupSize": gap, "upperMinusLower": value}
    return result


def review(rows):
    result = {}
    for policy in ("FIXED_INTERVAL", "SM2"):
        entries = [row for row in rows if row["policy"] == policy]
        valid = [row for row in entries if row.get("correct") is not None and row.get("novelItem")]
        result[policy] = {
            "eligible": len(entries), "observedNovelResponse": len(valid), "missing": len(entries)-len(valid),
            "correctRate": ratio(sum(row["correct"] for row in valid), len(valid)),
        }
    return result


def recommendation(snapshot):
    cutoff = snapshot.get("cutoff")
    if cutoff is None:
        return None
    from datetime import datetime
    from math import log2
    from recommend import train

    def instant(value):
        timestamp = datetime.fromisoformat(value.replace("Z", "+00:00"))
        if timestamp.utcoffset() is None:
            raise ValueError("Use timestamps with explicit UTC offsets")
        return timestamp

    boundary = instant(cutoff)
    catalog = set(snapshot["courses"])
    signals, truth, completed, weak = [], defaultdict(set), defaultdict(set), defaultdict(dict)
    for row in snapshot.get("events", []):
        user, course, progress = row["user"], row["course"], row["progress"]
        if course not in catalog:
            continue
        if instant(row["at"]) < boundary:
            signals.append({"user": user, "course": course, "progress": progress})
            if progress == 100:
                completed[user].add(course)
        elif progress > 0:
            truth[user].add(course)
    initial_users = {row["user"] for row in signals}
    for row in sorted(snapshot.get("preCutoffSignals", []), key=lambda row: instant(row["at"])):
        if instant(row["at"]) >= boundary or row["course"] not in catalog:
            continue
        probability = row.get("probability")
        if probability is not None and not 0 <= probability <= 1:
            raise ValueError("Mastery probabilities must be in [0, 1]")
        deficit = 1-probability if probability is not None and probability < .60 else 0
        weak[row["user"]][row["course"]] = bool(row["weak"]), deficit
    model = train(signals)
    reports = {}
    for variant in ("popular", "userCf", "itemCf", "fusion", "fusionBkt"):
        folds = {"all": [], "cold": [], "returning": []}
        for user, positives in sorted(truth.items()):
            candidates = catalog - completed[user]
            eligible = positives & candidates
            if not eligible:
                continue
            scores = model["scores"].get(user, {})
            maxima = {key: max((item[key] for item in scores.values()), default=0) or 1
                      for key in ("userCf", "itemCf")}

            def rank(course):
                item = scores.get(course, {})
                u = item.get("userCf", 0) / maxima["userCf"]
                i = item.get("itemCf", 0) / maxima["itemCf"]
                flag, deficit = weak[user].get(course, (False, 0))
                signal = {"popular": 0, "userCf": u, "itemCf": i, "fusion": .35*u+.35*i+.30*flag,
                          "fusionBkt": .30*u+.30*i+.20*(flag or deficit > 0)+.20*deficit}[variant]
                return -signal, -model["popular"].get(course, 0), course

            hits = [item in eligible for item in sorted(candidates, key=rank)[:10]]
            ideal = sum(1/log2(index+2) for index in range(min(10, len(eligible))))
            result = int(any(hits)), sum(hit/log2(index+2) for index, hit in enumerate(hits))/ideal
            folds["all"].append(result)
            folds["cold" if user not in initial_users else "returning"].append(result)
        reports[variant] = {key: {"n": len(rows), "hitRateAt10": mean(row[0] for row in rows) if rows else None,
                                  "ndcgAt10": mean(row[1] for row in rows) if rows else None}
                            for key, rows in folds.items()}
    return {"cutoff": cutoff, "catalogSize": len(catalog), "trainingEvents": len(signals),
            "holdoutUsers": len(truth), "variants": reports}

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("snapshot", type=Path)
    args = parser.parse_args()
    data = args.snapshot.read_bytes()
    snapshot = json.loads(data)
    print(json.dumps({
        "protocolVersion": "pilot-1",
        "snapshotSha256": hashlib.sha256(data).hexdigest(),
        "assessment": assessment(snapshot.get("assessment", [])),
        "anchorDiscrimination": discrimination(snapshot.get("anchors", [])),
        "review": review(snapshot.get("reviews", [])),
        "recommendation": recommendation(snapshot),
    }, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()

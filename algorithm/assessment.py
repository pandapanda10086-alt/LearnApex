from relations import forest, normalize, relation

VERSION = "assessment-1"


def build(questions, depth, digest, mode="ADAPTIVE"):
    if not 1 <= depth <= min(10, len(questions)) or len(questions) > 150:
        raise ValueError("Depth must be 1–10 and the bank must contain depth–150 questions")
    by_id = {item["id"]: item for item in questions}
    if len(by_id) != len(questions):
        raise ValueError("Duplicate version IDs")
    groups = {key: item["groups"] for key, item in by_id.items()}
    structures = {key: normalize(value) for key, value in groups.items()}
    points = {key: set().union(*value) for key, value in structures.items()}
    duplicates, edges = forest(groups)
    graph = [
        [a, b, kind]
        for a in sorted(groups) for b in sorted(groups) if a != b
        if (kind := relation(structures[a], structures[b])) != "INDEPENDENT"
    ]
    neighbors = {}
    for a, b, _ in edges:
        neighbors.setdefault(a, set()).add(b)
        neighbors.setdefault(b, set()).add(a)

    def tree(remaining, used, observed, target, previous=None):
        if not remaining:
            return None
        chosen = min(by_id.keys() - used, key=lambda key: (
            -len(points[key] - observed),
            abs(by_id[key]["difficulty"] - target),
            key not in neighbors.get(previous, ()),
            int(key),
        ))
        if mode == "FIXED":
            chosen = min(by_id.keys() - used, key=int)
        args = remaining - 1, used | {chosen}, observed | points[chosen]
        return {
            "id": chosen,
            "correct": tree(*args, min(5, target + 1), chosen),
            "incorrect": tree(*args, max(1, target - 1), chosen),
        }

    return {"version": VERSION, "inputDigest": digest, "depth": depth, "mode": mode, "graph": graph,
            "forest": [list(edge) for edge in edges], "duplicates": duplicates, "tree": tree(depth, set(), set(), 3)}

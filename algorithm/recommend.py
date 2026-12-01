from collections import Counter, defaultdict
from math import sqrt


def cosine(a, b):
    shared = a.keys() & b.keys()
    if len(shared) < 2:
        return 0.0
    return sum(a[key] * b[key] for key in sorted(shared)) / sqrt(
        sum(x*x for x in a.values()) * sum(x*x for x in b.values())
    )


def train(events):
    users, items = defaultdict(dict), defaultdict(dict)
    for event in sorted(events, key=lambda row: (row["user"], row["course"], row["progress"])):
        user, item = event["user"], event["course"]
        weight = 1 + event["progress"] / 100
        users[user][item] = items[item][user] = weight
    popular = Counter({item: len(weights) for item, weights in items.items()})
    scores = {}
    for user, profile in users.items():
        user_neighbors = sorted(
            ((cosine(profile, other), key) for key, other in users.items() if key != user),
            key=lambda pair: (-pair[0], pair[1]),
        )[:20]
        for item in items:
            if item in profile and profile[item] >= 2:
                continue
            u = sum(sim * users[key].get(item, 0) for sim, key in user_neighbors)
            i = sum(cosine(items[item], items[source]) * weight for source, weight in profile.items() if source != item)
            if u or i:
                scores.setdefault(user, {})[item] = {"userCf": round(u, 8), "itemCf": round(i, 8)}
    return {"version": "cf-1", "popular": dict(sorted(popular.items())), "scores": scores}

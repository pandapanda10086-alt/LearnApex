"""Create reproducible, balanced assignments from an authorized, de-identified roster."""
import argparse
import hashlib
import json
from collections import defaultdict
from pathlib import Path


def assign(snapshot):
    seed = snapshot["seed"]
    if not isinstance(seed, str) or not seed:
        raise ValueError("A frozen nonempty seed is required")
    by_stratum = defaultdict(list)
    seen = set()
    for entry in snapshot["participants"]:
        user = entry["user"]
        if user in seen:
            raise ValueError("Duplicate participant key")
        seen.add(user)
        by_stratum[entry["stratum"]].append(user)

    def digest(*parts):
        return hashlib.sha256(json.dumps([seed, *parts], ensure_ascii=False).encode()).digest()

    arms = {
        "assessment": ("FIXED", "ADAPTIVE"),
        "review": ("FIXED_INTERVAL", "SM2"),
    }
    result = {user: {} for user in sorted(seen)}
    for stratum, users in sorted(by_stratum.items()):
        for experiment, names in arms.items():
            ranked = sorted(users, key=lambda user: digest(experiment, stratum, user))
            start = digest(experiment, stratum)[0] % 2
            for index, user in enumerate(ranked):
                result[user][experiment] = names[(start + index) % 2]
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("roster", type=Path)
    args = parser.parse_args()
    raw = args.roster.read_bytes()
    print(json.dumps({
        "version": "pilot-1",
        "rosterSha256": hashlib.sha256(raw).hexdigest(),
        "assignment": assign(json.loads(raw)),
    }, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()

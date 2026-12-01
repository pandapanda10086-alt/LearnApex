from __future__ import annotations

from typing import FrozenSet, Iterable, Tuple

Structure = Tuple[FrozenSet[int], ...]


def normalize(groups: Iterable[Iterable[int]]) -> Structure:
    unique = {frozenset(group) for group in groups}
    if not unique or frozenset() in unique:
        raise ValueError("Every question requires nonempty knowledge groups")
    return tuple(sorted(unique, key=lambda group: tuple(sorted(group))))


def relation(parent: Structure, child: Structure) -> str:
    if not all(any(group >= item for group in parent) for item in child):
        return "INDEPENDENT"
    if all(any(group >= item for item in child) for group in parent):
        return "AND"
    return "OR"


def complexity(groups: Structure) -> tuple[int, int, int]:
    return max(map(len, groups)), sum(map(len, groups)), len(groups)


def forest(questions: dict[str, list[list[int]]]) -> tuple[dict[str, str], list[tuple[str, str, str]]]:
    representatives = {}
    duplicates = {}
    for question, raw in sorted(questions.items()):
        groups = normalize(raw)
        if groups in representatives:
            duplicates[question] = representatives[groups]
        else:
            representatives[groups] = question
    structures = {question: groups for groups, question in representatives.items()}
    edges = []
    for child, groups in structures.items():
        candidates = []
        for parent, parent_groups in structures.items():
            if complexity(parent_groups) <= complexity(groups):
                continue
            kind = relation(parent_groups, groups)
            if kind != "INDEPENDENT":
                candidates.append((kind, complexity(parent_groups), parent))
        if candidates:
            kind, _, parent = min(candidates)
            edges.append((parent, child, kind))

    valid_or_parents = set()
    for parent, groups in structures.items():
        children = [structures[child] for start, child, kind in edges if start == parent and kind == "OR"]
        if len(children) >= 2 and all(
            any(group >= item for items in children for item in items) for group in groups
        ):
            valid_or_parents.add(parent)
    return duplicates, sorted(
        edge for edge in edges if edge[2] == "AND" or edge[0] in valid_or_parents
    )

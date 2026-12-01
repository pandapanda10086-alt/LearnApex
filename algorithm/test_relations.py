import json
import unittest
from pathlib import Path

from relations import forest, normalize, relation


class RelationFixtureTest(unittest.TestCase):
    def test_golden_fixture(self):
        path = Path(__file__).parent / "fixtures" / "relations.json"
        fixture = json.loads(path.read_text(encoding="utf-8"))
        questions = fixture["questions"]
        for parent, child, expected in fixture["expectedRelations"]:
            with self.subTest(parent=parent, child=child):
                self.assertEqual(expected, relation(normalize(questions[parent]), normalize(questions[child])))
        self.assertEqual({1}, set(questions["B"][0]) & set(questions["G"][0]))
        duplicates, edges = forest(questions)
        self.assertEqual(fixture["expectedDuplicates"], duplicates)
        self.assertEqual(fixture["expectedEdges"], [list(edge) for edge in edges])

    def test_valid_or_edges(self):
        duplicates, edges = forest({"P": [[1, 2], [1, 3]], "L": [[2]], "R": [[3]]})
        self.assertEqual({}, duplicates)
        self.assertEqual([("P", "L", "OR"), ("P", "R", "OR")], edges)

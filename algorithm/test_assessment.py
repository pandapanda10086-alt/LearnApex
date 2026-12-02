import unittest

from assessment import build
from recommend import train


class AssessmentTest(unittest.TestCase):
    def test_branching_depth_and_relationship(self):
        bank = [
            {"id": "1", "difficulty": 3, "groups": [[1, 2]]},
            {"id": "2", "difficulty": 2, "groups": [[1]]},
            {"id": "3", "difficulty": 4, "groups": [[2]]},
        ]
        first = build(bank, 2, "a" * 64)
        self.assertEqual(first, build(list(reversed(bank)), 2, "a" * 64))
        self.assertEqual([["1", "2", "AND"], ["1", "3", "AND"]], first["forest"])
        self.assertEqual("3", first["tree"]["correct"]["id"])
        self.assertEqual("2", first["tree"]["incorrect"]["id"])
        self.assertIsNone(first["tree"]["correct"]["incorrect"])
        with self.assertRaises(ValueError):
            build(bank, 4, "a" * 64)

    def test_fixed_mode_uses_same_order_on_both_branches(self):
        bank = [{"id": str(i), "difficulty": i, "groups": [[i]]} for i in range(1, 4)]
        tree = build(list(reversed(bank)), 3, "b" * 64, "FIXED")["tree"]
        self.assertEqual("1", tree["id"])
        self.assertEqual(tree["correct"], tree["incorrect"])
        self.assertEqual("2", tree["correct"]["id"])

    def test_recommendation_repeatability(self):
        events = [{"user": user, "course": course, "progress": 40}
                  for user, courses in [("u1", ["a", "b"]), ("u2", ["a", "b", "c"]), ("u3", ["a", "b", "c"])]
                  for course in courses]
        result = train(events)
        self.assertEqual(result, train(list(reversed(events))))
        self.assertGreater(result["scores"]["u1"]["c"]["userCf"], 0)
        self.assertGreater(result["scores"]["u1"]["c"]["itemCf"], 0)
        self.assertEqual(3, result["popular"]["a"])

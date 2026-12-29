"""실행: python -m unittest Evaluation.tracks.conversation.model_compare.test_judgment"""
import unittest

from .judgment import SETTINGS, checked, runs_of


class JudgmentRunsTest(unittest.TestCase):
    def test_a_repeated_run_keeps_the_setting_and_only_changes_its_name(self) -> None:
        first, second = runs_of(["luna-low@1", "luna-low@2"])
        self.assertEqual(("luna-low@1", "luna-low@2"), (first.name, second.name))
        self.assertEqual((first.model, first.effort, first.temperature), (second.model, second.effort, second.temperature))
        self.assertEqual(SETTINGS, runs_of([]))
        with self.assertRaises(KeyError):
            runs_of(["없는 설정@1"])

    def test_only_a_question_with_fixed_conditions_is_checked_against_them(self) -> None:
        row = {"text": '{"conditions": ["조용함"]}'}
        self.assertIn("error", checked(row, ["넓음"]))
        self.assertNotIn("error", checked(row, None))


if __name__ == "__main__":
    unittest.main()

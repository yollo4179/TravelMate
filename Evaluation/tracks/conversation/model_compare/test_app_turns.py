"""실행: python -m unittest Evaluation.tracks.conversation.model_compare.test_app_turns"""
import unittest

from Evaluation.tracks.conversation.model_compare.app_turns import OWNED_JOB, differences, location_turns, plan_turns


class AppTurnsTest(unittest.TestCase):
    def test_the_twelve_location_questions_and_every_plan_case_are_sent_and_owned_jobs_come_last(self) -> None:
        self.assertEqual(len(location_turns()), 12)
        waits = [OWNED_JOB in turn["request"]["message"] for turn in plan_turns()]
        self.assertEqual((len(waits), waits), (16, sorted(waits)))

    def test_only_changed_facts_are_listed_and_the_spoken_line_is_not_one_of_them(self) -> None:
        before = {"L1": {"branch": "SEARCH_PLACES", "said": "가"}, "L2": {"branch": "CLARIFY", "said": "가"}}
        after = {"L1": {"branch": "SEARCH_PLACES", "said": "나"}, "L2": {"branch": "CHAT", "said": "가"}}
        self.assertEqual(differences(before, after), {"L2": {"branch": ("CLARIFY", "CHAT")}})
        with self.assertRaises(ValueError):
            differences(before, {"L1": after["L1"]})


if __name__ == "__main__":
    unittest.main()

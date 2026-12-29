import unittest
from unittest.mock import patch

import ask_through


def job(**result):
    return {"job": {"result": result}, "turn": {"data": {"jobId": "1"}}, "message": ""}


class AskThroughTest(unittest.TestCase):
    def test_every_question_back_is_answered_once_and_recorded(self) -> None:
        replies = [
            job(location={"status": "NEED_LOCATION"}),
            job(items=[], location={"status": "OK", "widerRadiusMeters": 2000}),
            job(items=[], location={"status": "OK", "widerRadiusMeters": 3000}),
        ]
        with patch.object(ask_through, "send", side_effect=replies) as send:
            steps = ask_through.ask("공원", {"NEED_LOCATION": {"latitude": 1.0, "longitude": 2.0, "name": "역"}}, "")
        sent = [call.args[2] for call in send.call_args_list]
        self.assertEqual([step.get("asked") for step in steps], ["NEED_LOCATION", "WIDER", None])
        self.assertEqual(sent[2]["current"], {"latitude": 1.0, "longitude": 2.0})
        self.assertEqual(sent[2]["radiusMeters"], 2000)

    def test_a_recommendation_needs_no_wider_search(self) -> None:
        found = job(items=[{"name": "공원"}], location={"status": "OK", "widerRadiusMeters": 2000})
        self.assertEqual(ask_through.asked_for(found), [])

    def test_buttons_are_pressed_once_wider_first_until_something_is_found(self) -> None:
        both = [{"use": "WHOLE_REGION"}, {"use": "SIMILAR_TYPES"}]
        replies = [
            job(items=[], nextSearches=both),
            job(items=[], nextSearches=[{"use": "NEXT_CANDIDATES"}, {"use": "SIMILAR_TYPES"}]),
            job(items=[{"name": "거리"}], nextSearches=[]),
        ]
        with patch.object(ask_through, "send", side_effect=replies) as send:
            steps = ask_through.ask("시장", {}, "")
        self.assertEqual([call.args[2]["previous"]["use"] for call in send.call_args_list[1:]], ["WHOLE_REGION", "SIMILAR_TYPES"])
        self.assertEqual([step.get("asked") for step in steps], ["WIDER", "SIMILAR_TYPES", None])


if __name__ == "__main__":
    unittest.main()

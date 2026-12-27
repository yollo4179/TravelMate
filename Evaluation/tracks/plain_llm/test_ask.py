"""python -m unittest Evaluation.tracks.plain_llm.test_ask"""
import unittest

from Evaluation.tracks.plain_llm.ask import SEARCH_PRICE, Side, cost, request_body
from Evaluation.tracks.plain_llm.blind import app_places
from Evaluation.tracks.plain_llm.score import usable


class AskTest(unittest.TestCase):
    def test_both_sides_get_the_same_instruction_and_only_web_searches(self) -> None:
        plain, web = (request_body("질문", side, "model") for side in Side)
        self.assertEqual(plain["instructions"].split("비워도 된다.")[0], web["instructions"].split("비워도 된다.")[0])
        self.assertNotIn("tools", plain)
        self.assertEqual(web["tools"][0]["type"], "web_search")

    def test_each_search_is_charged(self) -> None:
        usage = {"input_tokens": 1000, "input_tokens_details": {"cached_tokens": 1000}, "output_tokens": 0}
        response = {"usage": usage, "output": [{"type": "web_search_call"}, {"type": "web_search_call"}, {"type": "message"}]}
        self.assertAlmostEqual(cost(response), 0.000075 + 2 * SEARCH_PRICE)

    def test_the_app_counts_confirmed_places_before_the_partly_section_up_to_three(self) -> None:
        def section(*ids: int) -> dict:
            return {"items": [{"placeId": place, "name": str(place)} for place in ids], "placeNotes": []}
        row = {"job": {"result": section(1, 2) | {"partlyConfirmed": section(3, 4)}}}
        self.assertEqual([(place["name"], place["section"]) for place in app_places(row)], [("1", "CONFIRMED"), ("2", "CONFIRMED"), ("3", "PARTLY")])
        self.assertEqual(app_places({"job": None}), [])

    def test_a_usable_place_exists_fits_and_has_no_false_fact(self) -> None:
        self.assertEqual([usable(grade) for grade in ("OOO", "OOU", "OOX", "OUO", "XOO")], [True, True, False, False, False])


if __name__ == "__main__":
    unittest.main()

"""python -m unittest Evaluation.tracks.plain_llm.test_ask"""
import unittest

from Evaluation.tracks.plain_llm.ask import SEARCH_PRICE, Side, cost, request_body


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


if __name__ == "__main__":
    unittest.main()

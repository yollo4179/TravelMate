import unittest

from .calls import LUNA, MINI, UNSENT, ModelSetting
from .router import branch_of, counts, principled

PROMPT = "앞\n\n[branch]\n- CHAT: 대화\n- CLARIFY: 의도나 조건이 애매해서 추측하면 안 될 때. choices를 준다.\n"


class RouterCompareTest(unittest.TestCase):
    def test_principle_changes_only_its_lines_and_keeps_the_newline_style(self) -> None:
        changed = principled(PROMPT)
        self.assertIn("정보가 부족해도 먼저 검색한다", changed)
        self.assertIn("- CHAT: 대화\n", changed)
        self.assertEqual(changed.replace("\n", "\r\n"), principled(PROMPT.replace("\n", "\r\n")))
        with self.assertRaises(ValueError):
            principled("[branch] 없는 프롬프트")

    def test_failed_and_unusable_answers_never_count_as_search(self) -> None:
        search = {"text": '{"branch": "SEARCH_PLACES", "search_query": "공원"}'}
        empty = {"text": '{"branch": "SEARCH_PLACES", "search_query": null}'}
        rows = [{"expected": "SEARCH", "branch": branch_of(row)} for row in (search, empty, {"error": "429"})]
        self.assertEqual((1, 0, 2), counts(rows))

    def test_cached_and_written_tokens_have_their_own_price(self) -> None:
        usage = {"input_tokens": 1000, "input_tokens_details": {"cached_tokens": 600, "cache_write_tokens": 300}, "output_tokens": 100}
        self.assertAlmostEqual((100 * 0.10 + 600 * 0.01 + 300 * 0.125 + 100 * 0.5) / 1e6, LUNA.cost(usage))

    def test_setting_changes_only_what_it_names(self) -> None:
        body = {"model": "앱 모델", "temperature": 0.0, "input": ["그대로"], "stream": True}
        self.assertNotIn("temperature", ModelSetting("a", "m", "low", LUNA, UNSENT).apply(body))
        self.assertEqual(0.0, ModelSetting("b", "m", "none", MINI).apply(body)["temperature"])
        self.assertEqual(["그대로"], ModelSetting("b", "m", "none", MINI).apply(body)["input"])


if __name__ == "__main__":
    unittest.main()

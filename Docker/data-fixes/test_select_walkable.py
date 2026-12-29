"""python -m unittest Docker/data-fixes/test_select_walkable.py"""
import unittest

from select_walkable import official_fact


class OfficialFactTest(unittest.TestCase):
    def test_only_a_passable_route_without_any_difficulty_counts(self) -> None:
        cases = [
            ("출입구까지 턱이 없어 휠체어 접근 가능함_무장애 편의시설", "", "출입구까지 턱이 없어 휠체어 접근 가능함"),
            ("출입구까지 단차가 없어 휠체어 접근 가능함", "주출입구는 단차가 없음(흙/박석 구간 있음)",
             "출입구까지 단차가 없어 휠체어 접근 가능함 / 주출입구는 단차가 없음(흙/박석 구간 있음)"),
            ("출입구까지 평지로 연결되어 있으나 계단이 있는 구간 있음", "", None),
            ("출입구까지 턱이 없어 휠체어 접근 가능함", "출입통로가 좁아 휠체어 진입 어려움", None),
            ("휠체어 이용 불가능", "", None),
            ("출입구까지 경사로가 설치되어 있음", "자동문", None),
            ("", "", None),
        ]
        for route, passage, expected in cases:
            with self.subTest(route=route, passage=passage):
                self.assertEqual(official_fact(route, passage), expected)


if __name__ == "__main__":
    unittest.main()

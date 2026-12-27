"""조건을 NLI 가설 문장으로 바꾼다. LLM 없이 끝말만 보고 바꾸며, 조건마다 손으로 고치지 않는다."""
from __future__ import annotations

import re
from collections.abc import Callable
from dataclasses import dataclass
from re import Match, Pattern

FIRST_HANGUL = 0xAC00
FINALS = 28
FINAL_B = 17

PLACE_NOUNS = "공원|길|(?<!볼)(?<!먹)거리|골목|마을|산|절|궁궐|전망대|장소|공간|코스|산책로|정원|시장|박물관|미술관"
MOODS = "느낌|분위기|감성|기분|재미|매력"
PEOPLE = "아이|동생|부모님|친구|가족|어르신|조카|손주|연인"
TIMES = "저녁|아침|낮|밤|날|주말|봄|여름|가을|겨울"


def final_of(word: str) -> int:
    return (ord(word[-1]) - FIRST_HANGUL) % FINALS


def with_final(word: str, final: int) -> str:
    return word[:-1] + chr(ord(word[-1]) - final_of(word) + final)


def particle(word: str, after_consonant: str, after_vowel: str) -> str:
    return word + (after_consonant if final_of(word) else after_vowel)


@dataclass(frozen=True)
class Rule:
    """끝말이 맞으면 문장을 만든다. 위에서부터 처음 맞는 하나만 쓴다."""

    ending: Pattern[str]
    sentence: Callable[[Match[str]], str]


def rule(ending: str, sentence: Callable[[Match[str]], str]) -> Rule:
    return Rule(re.compile(ending), sentence)


RULES = (
    rule(r"^(.+) (곳|데)$", lambda m: f"이곳은 {m[1]} 곳이다."),
    rule(r"^(.+)고 싶(어|은|음|어짐)$", lambda m: f"이곳은 {m[1]}기에 좋은 곳이다."),
    rule(r"^(.+)가는데$", lambda m: f"이곳은 {m[1]}가기에 좋은 곳이다."),
    rule(r"^(.+(면서|러서))$", lambda m: f"이곳은 {m[1]} 머물기에 좋은 곳이다."),
    rule(rf"^(.*({MOODS}))$", lambda m: f"이곳에는 {particle(m[1], '이', '가')} 있다."),
    rule(r"^(.+기)$", lambda m: f"이곳은 {m[1]}에 좋은 곳이다."),
    rule(r"^(.+[있없좋많않])음$", lambda m: f"이곳은 {m[1]}다."),
    rule(r"^(.+)움$", lambda m: f"이곳은 {with_final(m[1], FINAL_B)}다."),
    rule(r"^(.+)됨$", lambda m: f"이곳은 {m[1]}된다."),
    rule(r"^(.+)듦$", lambda m: f"이곳은 {m[1]}든다."),
    rule(r"^(.+)생김$", lambda m: f"이곳은 {m[1]}생겼다."),
    rule(r"^(.*[임함참짐])$", lambda m: f"이곳은 {with_final(m[1], 0)}다."),
    rule(r"^(.+(는|은|한|운))$", lambda m: f"이곳은 {m[1]} 곳이다."),
    rule(r"^(.+(게|않고))$", lambda m: f"이곳은 {m[1]} 즐길 수 있는 곳이다."),
    rule(rf"^(.*({PLACE_NOUNS}))$", lambda m: f"이곳은 {particle(m[1], '이', '')}다."),
    rule(r"^(.*혼자)$", lambda m: f"이곳은 {m[1]} 가기 좋은 곳이다."),
    rule(rf"^(.*({PEOPLE}))$", lambda m: f"이곳은 {m[1]}에게 좋은 곳이다."),
    rule(rf"^(.*({TIMES}))$", lambda m: f"이곳은 {m[1]}에 가기 좋은 곳이다."),
    rule(r"^(.*(무료|유료))$", lambda m: f"이곳은 {m[1]}다."),
    rule(r"^(.*운영)$", lambda m: f"이곳은 {m[1]}한다."),
    rule(r"^(.+)$", lambda m: f"이곳에서는 {particle(m[1], '을', '를')} 즐길 수 있다."),
)


def hypothesis(condition: str) -> str:
    matched = next((each, found) for each in RULES if (found := each.ending.match(condition.strip())))
    return matched[0].sentence(matched[1])
